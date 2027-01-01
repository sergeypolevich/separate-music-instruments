"""Practice time (version 33): seconds per local day and song, and judged takes' numbers, kept after the project."""
from tests.test_plugins import _app


def test_practice_time_adds_up_per_day_and_song_and_keeps_takes(tmp_path):
    call, *_ = _app(tmp_path)
    assert call("GET", "/api/v1/practice").json() == {"days": [], "takes": []}
    send = lambda **body: call("POST", "/api/v1/practice", {"project_id": "p-1", "title": "Song", "day": "2026-12-31", **body})
    assert send(playing=30).status_code == 204
    assert send(playing=12.5, recording=17.5, title="Song (live)").status_code == 204
    assert send(day="2027-01-01", playing=5, take={"at": "2027-01-01T10:00:00.000Z", "part": "bass", "on_time": 0.62, "right_notes": None, "all_played": 0.9}).status_code == 204
    history = call("GET", "/api/v1/practice").json()
    assert history["days"] == [
        {"day": "2026-12-31", "project_id": "p-1", "title": "Song (live)", "playing": 42.5, "recording": 17.5},
        {"day": "2027-01-01", "project_id": "p-1", "title": "Song", "playing": 5.0, "recording": 0.0}]
    assert history["takes"] == [{"project_id": "p-1", "at": "2027-01-01T10:00:00.000Z", "day": "2027-01-01", "title": "Song",
                                 "part": "bass", "on_time": 0.62, "right_notes": None, "all_played": 0.9}]
    # the same take sent again is not counted twice
    send(day="2027-01-01", take={"at": "2027-01-01T10:00:00.000Z", "part": "bass", "on_time": 0.62})
    assert len(call("GET", "/api/v1/practice").json()["takes"]) == 1


def test_practice_time_refuses_what_is_not_practice(tmp_path):
    call, *_ = _app(tmp_path)
    good = {"project_id": "p-1", "title": "Song", "day": "2026-12-31", "playing": 30}
    for bad in ({"playing": -1}, {"playing": 3601}, {"day": "31.12.2026"}, {"project_id": "../x"}, {"title": "x" * 301},
                {"extra": 1}, {"take": {"at": "now", "part": "bass"}}, {"take": {"at": "2027-01-01T10:00:00Z", "part": "bass", "on_time": 2}}):
        assert call("POST", "/api/v1/practice", {**good, **bad}).status_code == 422, bad
    assert call("GET", "/api/v1/practice").json()["days"] == []
