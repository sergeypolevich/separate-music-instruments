from dataclasses import replace
import threading

from audio_stems.models import BatchStatus, JobStatus, SeparationOptions, SourceKind, SourceRequest
from audio_stems.separator import StemSeparator
from audio_stems.db import SqliteMetadataStore
from tests import test_jobs as job_fixtures
from audio_stems.youtube import PytubeDownloader
from audio_stems.config import Settings
from audio_stems.pipeline import DatabaseWorker, build_worker


class FakeOrchestrator:
    def __init__(self, store, *, fail=False):
        self.store = store
        self.fail = fail
        self.calls = []

    def download_phase(self, receipt, sources, owner_id):
        self.calls.append((receipt, tuple(sources), owner_id))
        if self.fail:
            raise RuntimeError("worker crashed")
        return {}

    def separation_phase(self, receipt, sources, owner_id, downloaded):
        self.calls.append(("separated", receipt.batch_id))


def test_worker_claims_persisted_batch_and_passes_saved_inputs_and_options(tmp_path):
    store = SqliteMetadataStore(tmp_path / "audio_stems.pipeline.db")
    requests = [
        SourceRequest(SourceKind.SEARCH_QUERY, "Track one"),
        SourceRequest(SourceKind.VIDEO_URL, "https://youtube.com/watch?v=video-2"),
    ]
    selected = SeparationOptions("htdemucs", "cpu")
    store.create_batch("client-1", requests, separation_options=selected)
    orchestrator = FakeOrchestrator(store)

    assert DatabaseWorker(store, orchestrator).run_once() is True

    receipt, restored_sources, owner_id = orchestrator.calls[0]
    assert restored_sources == tuple(requests)
    assert receipt.separation_options == selected
    assert owner_id == "client-1" and orchestrator.calls[1] == ("separated", receipt.batch_id)
    assert store.get_batch(receipt.batch_id, "client-1").status == BatchStatus.PROCESSING.value


def test_a_later_batch_downloads_while_an_earlier_one_separates(tmp_path):
    store = SqliteMetadataStore(tmp_path / "audio_stems.pipeline.db")
    first = store.create_batch("client-1", [SourceRequest(SourceKind.SEARCH_QUERY, "One")])
    orchestrator = FakeOrchestrator(store)
    separating, second_downloaded, stop = threading.Event(), threading.Event(), threading.Event()
    second = []

    def download_phase(receipt, sources, owner_id):
        if receipt.batch_id != first.batch_id:
            second_downloaded.set()
        return {}

    def separation_phase(receipt, sources, owner_id, downloaded):
        orchestrator.calls.append(receipt.batch_id)
        if receipt.batch_id == first.batch_id:
            separating.set()
            second.append(store.create_batch("client-1", [SourceRequest(SourceKind.SEARCH_QUERY, "Two")]))
            assert second_downloaded.wait(5)  # the second batch's download did not wait for this separation
        else:
            stop.set()

    orchestrator.download_phase, orchestrator.separation_phase = download_phase, separation_phase
    worker = DatabaseWorker(store, orchestrator, poll_seconds=0.01)
    runner = threading.Thread(target=worker.run_forever, args=(stop,))
    runner.start()
    runner.join(10)
    stop.set()  # a failed check must not leave the worker running
    assert not runner.is_alive() and orchestrator.calls == [first.batch_id, second[0].batch_id]


def test_worker_exception_is_recovered_to_failed_without_claiming_as_resumable(tmp_path):
    store = SqliteMetadataStore(tmp_path / "audio_stems.pipeline.db")
    requests = [SourceRequest(SourceKind.SEARCH_QUERY, "Track")]
    receipt = store.create_batch("client-1", requests)
    orchestrator = FakeOrchestrator(store, fail=True)

    worker = DatabaseWorker(store, orchestrator)
    assert worker.run_once() is False

    job = store.get_job(receipt.job_ids[0], "client-1")
    batch = store.get_batch(receipt.batch_id, "client-1")
    assert job.status is JobStatus.FAILED
    assert job.error_summary == "Interrupted by worker failure; submit the source again to retry"
    assert batch.status == BatchStatus.FAILED.value
    assert worker.run_once() is False


def test_restart_recovery_keeps_completed_jobs_and_fails_only_unfinished_jobs(tmp_path):
    store = SqliteMetadataStore(tmp_path / "audio_stems.pipeline.db")
    requests = [
        SourceRequest(SourceKind.SEARCH_QUERY, "Complete"),
        SourceRequest(SourceKind.SEARCH_QUERY, "Interrupted"),
    ]
    receipt = store.create_batch("client-1", requests)
    store.claim_next_batch()
    store.transition_job(receipt.job_ids[0], JobStatus.DOWNLOADING, stage="download")
    store.transition_job(receipt.job_ids[0], JobStatus.DOWNLOADED, stage="download")
    store.transition_job(receipt.job_ids[0], JobStatus.SEPARATING, stage="separation")
    store.transition_job(receipt.job_ids[0], JobStatus.COMPLETED, stage="completed")

    recovered = store.recover_interrupted_batches()

    assert recovered == 1
    assert store.get_job(receipt.job_ids[0], "client-1").status is JobStatus.COMPLETED
    assert store.get_job(receipt.job_ids[1], "client-1").status is JobStatus.FAILED
    assert store.get_batch(receipt.batch_id, "client-1").status == BatchStatus.PARTIAL.value
    assert store.claim_next_batch() is None


def test_worker_composition_uses_local_adapters_and_configured_database(tmp_path):
    database = tmp_path / "audio_stems.pipeline.db"
    settings = replace(
        Settings.load(environ={}, dotenv_path=tmp_path / "missing.env"),
        database_url=f"sqlite:///{database.as_posix()}",
        storage_root=tmp_path / "media",
        temp_root=tmp_path / "temp",
    )

    worker = build_worker(settings)

    assert isinstance(worker, DatabaseWorker)
    assert isinstance(worker.orchestrator.downloader, PytubeDownloader)
    assert isinstance(worker.orchestrator.separator, StemSeparator)
    assert database.exists()


def test_worker_keeps_batch_download_phase_before_any_separation(tmp_path):
    orchestrator, store, _, events, _, _ = job_fixtures.build_orchestrator(tmp_path)
    requests = [
        SourceRequest(SourceKind.SEARCH_QUERY, "first"),
        SourceRequest(SourceKind.SEARCH_QUERY, "second"),
    ]
    store.create_batch("client-1", requests)

    assert DatabaseWorker(store, orchestrator).run_once() is True

    kinds = [kind for kind, _ in events]
    assert max(i for i, kind in enumerate(kinds) if kind == "download") < min(
        i for i, kind in enumerate(kinds) if kind == "separate"
    )


def test_after_a_restart_for_an_update_interrupted_work_goes_on_and_finished_work_is_not_redone(tmp_path):
    orchestrator, store, _, events, _, _ = job_fixtures.build_orchestrator(tmp_path)
    receipt = store.create_batch("client-1", [SourceRequest(SourceKind.SEARCH_QUERY, "first"),
                                              SourceRequest(SourceKind.SEARCH_QUERY, "second")])
    store.claim_next_batch()
    for status in (JobStatus.DOWNLOADING, JobStatus.DOWNLOADED, JobStatus.SEPARATING, JobStatus.COMPLETED):
        store.transition_job(receipt.job_ids[0], status, stage="x")
    for status in (JobStatus.DOWNLOADING, JobStatus.DOWNLOADED, JobStatus.SEPARATING):  # the update stopped it here
        store.transition_job(receipt.job_ids[1], status, stage="x")
    marker = tmp_path / "resume-after-update"
    marker.touch()
    worker = DatabaseWorker(store, orchestrator, resume_marker=marker)

    assert worker.recover_on_start() == 1
    assert not marker.exists()  # only this start resumes; a later crash fails work as before
    assert store.get_job(receipt.job_ids[1], "client-1").status is JobStatus.QUEUED
    assert worker.run_once() is True

    assert events == [("search", "second"), ("download", "id-second"), ("separate", events[2][1])]  # not "first" again
    assert store.get_job(receipt.job_ids[0], "client-1").status is JobStatus.COMPLETED
    assert store.get_job(receipt.job_ids[1], "client-1").status is JobStatus.COMPLETED
    assert store.get_batch(receipt.batch_id, "client-1").status == BatchStatus.COMPLETED.value


def test_without_the_update_marker_a_restart_fails_interrupted_work_as_before(tmp_path):
    store = SqliteMetadataStore(tmp_path / "audio_stems.pipeline.db")
    receipt = store.create_batch("client-1", [SourceRequest(SourceKind.SEARCH_QUERY, "Track")])
    store.claim_next_batch()

    DatabaseWorker(store, FakeOrchestrator(store), resume_marker=tmp_path / "resume-after-update").recover_on_start()

    assert store.get_job(receipt.job_ids[0], "client-1").status is JobStatus.FAILED
