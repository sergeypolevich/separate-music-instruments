"""Windows-safe local media storage: audio at the root, stems flat under Stems/<title>/."""
from __future__ import annotations

import hashlib
import json
import logging
import os
from pathlib import Path, PurePosixPath, PureWindowsPath
import re
import shutil
from threading import RLock
import time
from typing import Sequence
from uuid import UUID, uuid4

import numpy as np
import soundfile

from audio_stems.models import (
    AdapterError,
    DownloadedAudio,
    FailureCategory,
    MediaAsset,
    MediaAssetType,
    StemArtifact,
    StorageTarget,
    VideoCandidate,
    disk_full_error,
    is_disk_full,
)


_INVALID_FILENAME_CHARS = re.compile(r'[<>:"/\\|?*]')
_WHITESPACE = re.compile(r"\s+")
_EXTENSION = re.compile(r"^[A-Za-z0-9]{1,10}$")
_STEM_NAME = re.compile(r"^[A-Za-z0-9_-]{1,40}$")
_INDEX_LOCK = RLock()
logger = logging.getLogger("audio_stems.storage")
# New stems are FLAC; projects made before version 10 keep their WAV stems.
_STEM_FORMATS = ("flac", "wav")
_BLOCK_FRAMES = 1 << 20
_MIN_FREE_BYTES = 64 * 2**20  # a write that fails with less than this left is treated as a full disk
# Files a user may open as a new project: whatever the bundled ffmpeg decodes and validate_audio_file recognizes.
UPLOAD_FORMATS = ("mp3", "wav", "flac", "m4a", "mp4", "aac", "ogg", "opus", "webm", "aiff", "aif", "wma")
_UPLOAD_TOKEN = re.compile(r"^[0-9a-f]{16}\.[a-z0-9]{1,10}$")
_PLUGIN_ID = re.compile(r"^[a-z0-9][a-z0-9-]{0,39}$")
_PLUGIN_FILE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,79}\.[a-z0-9]{1,10}$")  # a plugin's own names: take-3.wav


def _file_peak(path: Path) -> float:
    with soundfile.SoundFile(path) as source:
        return max((float(abs(block).max()) for block in source.blocks(_BLOCK_FRAMES, dtype="float32")), default=0.0)


def safe_filename(title: str) -> str:
    """Convert a title to a readable filename safe for Windows."""
    title = _INVALID_FILENAME_CHARS.sub("_", title)
    title = _WHITESPACE.sub(" ", title).strip().rstrip(". ")

    reserved = {
        "CON", "PRN", "AUX", "NUL",
        *(f"COM{i}" for i in range(1, 10)),
        *(f"LPT{i}" for i in range(1, 10)),
    }
    if title.split(".", 1)[0].upper() in reserved:
        title = "_" + title
    return title or "untitled"


class LocalMediaStorage:
    """Allocate safe local paths and expose relative keys for saved assets."""

    def __init__(
        self,
        root: Path,
        *,
        stems_root: Path | None = None,
        temp_root: Path | None = None,
    ) -> None:
        self.root = root.expanduser().resolve()
        self.stems_root = (stems_root or self.root / "Stems").expanduser().resolve()
        self.temp_root = (temp_root or self.root / "_demucs_temp").expanduser().resolve()
        if not self.stems_root.is_relative_to(self.root):
            raise ValueError("The stems directory must be inside the storage root")
        self._index_path = self.root / ".audio-stems" / "audio_stems.models.json"
        # Files a plugin keeps for a project (version 24, the practice plugin's takes): Plugins/<plugin>/<project>/.
        self.plugins_root = self.root / "Plugins"
        # The user's own exports (version 26): a mix or a take as FLAC; no project owns them, nothing here deletes them.
        self.exports_root = self.root / "Exports"

    def _read_index(self) -> dict[str, str]:
        if not self._index_path.exists():
            return {}
        try:
            data = json.loads(self._index_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise AdapterError("Local storage identity index could not be read", FailureCategory.PERMANENT) from exc
        if not isinstance(data, dict) or any(not isinstance(k, str) or not isinstance(v, str) for k, v in data.items()):
            raise AdapterError("Local storage identity index has an invalid format", FailureCategory.PERMANENT)
        return data

    def _write_index(self, data: dict[str, str]) -> None:
        try:
            self._index_path.parent.mkdir(parents=True, exist_ok=True)
            temporary = self._index_path.with_suffix(".tmp")
            temporary.write_text(json.dumps(data, ensure_ascii=False, sort_keys=True), encoding="utf-8")
            temporary.replace(self._index_path)
        except OSError as exc:
            if is_disk_full(exc):
                raise disk_full_error() from exc
            raise AdapterError("Local storage identity index could not be saved", FailureCategory.TRANSIENT) from exc

    @staticmethod
    def _source_suffix(source_id: str) -> str:
        safe = safe_filename(source_id)
        if safe != source_id:
            digest = hashlib.sha256(source_id.encode("utf-8")).hexdigest()[:8]
            safe = f"{safe[:24]}-{digest}"
        return safe

    def _claim_title(self, namespace: str, title: str, source_id: str | None) -> str:
        safe_title = safe_filename(title)
        if not source_id:
            return safe_title

        index_key = f"{namespace}:{safe_title.casefold()}"
        identity_key = f"source:{namespace}:{source_id}"
        with _INDEX_LOCK:
            index = self._read_index()
            assigned_title = index.get(identity_key)
            if assigned_title is not None:
                return assigned_title
            known_source = index.get(index_key)
            if known_source is None:
                # Existing files without an index are legacy baseline outputs.
                # Claim the readable name for their first source to preserve reuse.
                index[index_key] = source_id
                assigned_title = safe_title
            elif known_source == source_id:
                assigned_title = safe_title
            else:
                assigned_title = f"{safe_title}--{self._source_suffix(source_id)}"
            index[identity_key] = assigned_title
            self._write_index(index)
            return assigned_title

    def _key_for(self, path: Path) -> str:
        resolved = path.resolve()
        if not resolved.is_relative_to(self.root):
            raise AdapterError("Storage path is outside the configured root", FailureCategory.INVALID_INPUT)
        return resolved.relative_to(self.root).as_posix()

    def resolve_path(self, storage_key: str) -> Path:
        if (
            not storage_key
            or "\\" in storage_key
            or any(ord(char) < 32 or char in '<>:"|?*' for char in storage_key)
        ):
            raise AdapterError("Invalid storage key", FailureCategory.INVALID_INPUT)
        posix_key = PurePosixPath(storage_key)
        windows_key = PureWindowsPath(storage_key)
        if posix_key.is_absolute() or windows_key.is_absolute() or windows_key.drive:
            raise AdapterError("Absolute storage keys are not allowed", FailureCategory.INVALID_INPUT)
        if any(part in {"", ".", ".."} for part in posix_key.parts):
            raise AdapterError("Storage key traversal is not allowed", FailureCategory.INVALID_INPUT)
        target = self.root.joinpath(*posix_key.parts).resolve()
        if not target.is_relative_to(self.root):
            raise AdapterError("Storage key escapes the configured root", FailureCategory.INVALID_INPUT)
        return target

    def audio_target(self, title: str, extension: str, source_id: str | None = None) -> StorageTarget:
        extension = extension.lstrip(".")
        if not _EXTENSION.fullmatch(extension):
            raise AdapterError("Invalid audio extension", FailureCategory.INVALID_INPUT)
        name = self._claim_title("audio", title, source_id)
        path = self.root / f"{name}.{extension}"
        try:
            path.parent.mkdir(parents=True, exist_ok=True)
        except OSError as exc:
            raise AdapterError("Audio storage directory could not be created", FailureCategory.TRANSIENT) from exc
        return StorageTarget(self._key_for(path), path)

    def find_existing_audio(self, source: VideoCandidate) -> DownloadedAudio | None:
        """Reuse an audio file only when its container has a recognizable header."""
        if not self.root.is_dir():
            return None
        index = self._read_index()
        identity_key = f"source:audio:{source.source_id}"
        title = index.get(identity_key)
        if title is None:
            safe_title = safe_filename(source.title)
            known_source = index.get(f"audio:{safe_title.casefold()}")
            title = (
                f"{safe_title}--{self._source_suffix(source.source_id)}"
                if known_source is not None and known_source != source.source_id
                else safe_title
            )
        allowed_extensions = ("webm", "m4a", "opus", "mp3", "ogg", "flac", "aac", "wma", "aiff", "aif", "wav", "mp4")
        try:
            matches = {
                path.suffix[1:].lower(): path
                for path in self.root.iterdir()
                if path.is_file()
                and path.stem.casefold() == title.casefold()
                and path.suffix[1:].lower() in allowed_extensions
                and path.stat().st_size > 0
                and self.validate_audio_file(path, path.suffix[1:].lower())
            }
        except OSError as exc:
            raise AdapterError("Audio storage could not be searched", FailureCategory.TRANSIENT) from exc
        for extension in allowed_extensions:
            path = matches.get(extension)
            if path is not None:
                if index.get(identity_key) is None:
                    self._claim_title("audio", source.title, source.source_id)
                stored_source = VideoCandidate(source.source_id, title, source.url, source.duration_seconds)
                return DownloadedAudio(path, stored_source, extension, path.stat().st_size)
        return None

    @staticmethod
    def validate_audio_file(path: Path, media_format: str) -> bool:
        """Check basic container/frame markers without decoding audio samples."""
        try:
            with path.open("rb") as audio_file:
                header = audio_file.read(16)
            extension = media_format.lower().lstrip(".")
            if extension == "webm":
                return len(header) >= 8 and header.startswith(b"\x1aE\xdf\xa3")
            if extension in {"m4a", "mp4"}:
                return len(header) >= 12 and header[4:8] == b"ftyp"
            if extension == "mp3":
                return header.startswith(b"ID3") or (
                    len(header) >= 2 and header[0] == 0xFF and (header[1] & 0xE0) == 0xE0
                )
            if extension in {"ogg", "opus"}:
                return header.startswith(b"OggS")
            if extension == "flac":
                return header.startswith(b"fLaC")
            if extension == "wav":
                return len(header) >= 12 and header.startswith(b"RIFF") and header[8:12] == b"WAVE"
            if extension == "aac":
                return len(header) >= 2 and header[0] == 0xFF and (header[1] & 0xF6) == 0xF0
            if extension == "wma":
                return header.startswith(bytes.fromhex("3026b2758e66cf11a6d900aa0062ce6c"))
            if extension in {"aiff", "aif"}:
                return len(header) >= 12 and header.startswith(b"FORM") and header[8:12] in {b"AIFF", b"AIFC"}
        except OSError:
            return False
        return False

    def quarantine_audio(self, path: Path) -> Path | None:
        if not path.exists():
            return None
        self._key_for(path)
        recovery_dir = self.temp_root / "_recovery"
        try:
            recovery_dir.mkdir(parents=True, exist_ok=True)
            destination = recovery_dir / f"{path.name}.{uuid4().hex}.quarantined"
            path.replace(destination)
            return destination
        except OSError as exc:
            raise AdapterError("Invalid audio could not be preserved for recovery", FailureCategory.TRANSIENT) from exc

    def stem_directory(self, title: str, source_id: str | None = None, variant: str | None = None) -> Path:
        """``Stems/<title>/``, or ``Stems/<title> (<variant>)/`` for stems of another model."""
        if variant:
            name = self._claim_title(f"stems:{variant}", f"{title} ({variant})", source_id)
        else:
            name = self._claim_title("stems", title, source_id)
        path = (self.stems_root / name).resolve()
        if not path.is_relative_to(self.stems_root):
            raise AdapterError("Stem directory escapes the configured root", FailureCategory.INVALID_INPUT)
        try:
            path.mkdir(parents=True, exist_ok=True)
        except OSError as exc:
            raise AdapterError("Stem directory could not be created", FailureCategory.TRANSIENT) from exc
        return path

    def stem_file_target(
        self, title: str, stem_name: str, source_id: str | None = None, extension: str = "flac",
        variant: str | None = None,
    ) -> StorageTarget:
        if not _STEM_NAME.fullmatch(stem_name) or extension not in _STEM_FORMATS:
            raise AdapterError("Invalid stem name", FailureCategory.INVALID_INPUT)
        path = self.stem_directory(title, source_id, variant) / f"{stem_name}.{extension}"
        return StorageTarget(self._key_for(path), path)

    def temporary_directory(self, title: str, source_id: str | None = None) -> Path:
        name = self._claim_title("temp", title, source_id)
        return self.temp_root / name

    def stems_complete(
        self,
        title: str,
        expected_stems: Sequence[str],
        source_id: str | None = None,
        variant: str | None = None,
    ) -> bool:
        return self.existing_stems(title, expected_stems, source_id, variant) is not None

    def existing_stems(
        self,
        title: str,
        expected_stems: Sequence[str],
        source_id: str | None = None,
        variant: str | None = None,
    ) -> dict[str, Path] | None:
        """Return a complete stored set in one format (FLAC, or WAV from older versions), else None."""
        directory = self.stem_directory(title, source_id, variant)
        for extension in _STEM_FORMATS:
            paths = {stem: directory / f"{stem}.{extension}" for stem in expected_stems}
            if all(path.is_file() for path in paths.values()):
                return paths
        return None

    def remove_temporary_directory(self, title: str, source_id: str | None = None) -> None:
        shutil.rmtree(self.temporary_directory(title, source_id), ignore_errors=True)

    @property
    def _uploads(self) -> Path:
        return self.temp_root / "uploads"

    def new_upload_path(self) -> Path:
        """A fresh temporary file for an incoming upload; `finish_upload` checks and names it."""
        try:
            self._uploads.mkdir(parents=True, exist_ok=True)
        except OSError as exc:
            raise AdapterError("Upload folder could not be created", FailureCategory.TRANSIENT) from exc
        return self._uploads / f"{uuid4().hex}.part"

    def finish_upload(self, partial: Path, filename: str) -> str:
        """Check an uploaded file's type and header and name it by its content: returns the token
        `<sha256[:16]>.<extension>`. The same file uploaded twice gets the same token, so its audio is reused."""
        extension = PurePosixPath(filename.lower()).suffix.lstrip(".")
        try:
            if extension not in UPLOAD_FORMATS or not self.validate_audio_file(partial, extension):
                raise AdapterError("Unsupported or damaged audio file", FailureCategory.INVALID_INPUT)
            with partial.open("rb") as upload:
                digest = hashlib.file_digest(upload, "sha256").hexdigest()[:16]
            token = f"{digest}.{extension}"
            partial.replace(self._uploads / token)
            return token
        except OSError as exc:
            raise AdapterError("Upload could not be saved", FailureCategory.TRANSIENT) from exc
        finally:
            partial.unlink(missing_ok=True)

    def upload_path(self, token: str) -> Path:
        if not _UPLOAD_TOKEN.fullmatch(token):
            raise AdapterError("Invalid upload reference", FailureCategory.INVALID_INPUT)
        return self._uploads / token

    def upload_audio(self, token: str, source: VideoCandidate) -> DownloadedAudio:
        path = self.upload_path(token)
        try:
            return DownloadedAudio(path, source, path.suffix.lstrip("."), path.stat().st_size)
        except OSError as exc:
            raise AdapterError("The uploaded file is no longer there", FailureCategory.NOT_FOUND) from exc

    def remove_upload(self, token: str) -> None:
        self.upload_path(token).unlink(missing_ok=True)

    def save_audio(self, job_id: UUID, audio: DownloadedAudio) -> MediaAsset:
        target = self.audio_target(audio.source.title, audio.media_format, audio.source.source_id)
        try:
            target.path.parent.mkdir(parents=True, exist_ok=True)
            if target.path.is_file() and not self.validate_audio_file(target.path, audio.media_format):
                self.quarantine_audio(target.path)
            if not target.path.is_file():
                if audio.path.resolve() != target.path.resolve():
                    shutil.copy2(audio.path, target.path)
            size = target.path.stat().st_size
        except OSError as exc:
            raise AdapterError("Audio asset could not be saved", FailureCategory.TRANSIENT) from exc
        if not self.validate_audio_file(target.path, audio.media_format):
            raise AdapterError("Downloaded audio has an invalid container header", FailureCategory.PERMANENT)
        return MediaAsset(uuid4(), job_id, MediaAssetType.SOURCE_AUDIO, target.storage_key, size, media_format=audio.media_format)

    def save_stem(
        self,
        job_id: UUID,
        track_title: str,
        source_id: str | None,
        stem: StemArtifact,
        variant: str | None = None,
    ) -> MediaAsset:
        extension = stem.path.suffix.lower().lstrip(".")
        target = self.stem_file_target(track_title, stem.name, source_id, extension, variant)
        try:
            target.path.parent.mkdir(parents=True, exist_ok=True)
            if stem.path.resolve() != target.path.resolve():
                shutil.copy2(stem.path, target.path)
            size = target.path.stat().st_size
        except OSError as exc:
            if is_disk_full(exc):
                raise disk_full_error() from exc
            raise AdapterError("Stem asset could not be saved", FailureCategory.TRANSIENT) from exc
        return MediaAsset(
            uuid4(), job_id, MediaAssetType.STEM, target.storage_key, size, stem_name=stem.name, media_format=extension
        )

    def save_stems(
        self,
        job_id: UUID,
        track_title: str,
        source_id: str | None,
        stems: Sequence[StemArtifact],
        level: float = 1.0,
        variant: str | None = None,
    ) -> list[MediaAsset]:
        """Store float stems as 16-bit FLAC, all scaled by one gain that undoes the separator's
        ``level`` as far as nothing clips: the balance between stems stays exactly as separated.
        Each float file is deleted once stored."""
        try:
            peak = max(_file_peak(stem.path) for stem in stems)
        except (OSError, RuntimeError) as exc:
            raise AdapterError("Separator returned an unreadable stem", FailureCategory.PERMANENT) from exc
        gain = min(1.0 / level, 0.999 / peak) if peak > 0 else 1.0 / level
        assets = []
        for stem in stems:
            target = self.stem_file_target(track_title, stem.name, source_id, variant=variant)
            partial = target.path.with_name(target.path.name + ".part")
            try:
                # Level 0.5: 4x faster than the maximum for 1-2 % larger files (still lossless).
                with soundfile.SoundFile(stem.path) as source, soundfile.SoundFile(
                    partial, "w", source.samplerate, source.channels, "PCM_16", format="FLAC", compression_level=0.5
                ) as output:
                    for block in source.blocks(_BLOCK_FRAMES, dtype="float32"):
                        output.write(block * gain)
                os.replace(partial, target.path)
                stem.path.unlink(missing_ok=True)
            except (OSError, RuntimeError) as exc:  # libsndfile reports write failures as RuntimeError
                partial.unlink(missing_ok=True)
                full = isinstance(exc, OSError) and is_disk_full(exc)
                if full or shutil.disk_usage(target.path.parent).free < _MIN_FREE_BYTES:
                    raise disk_full_error() from exc
                raise AdapterError("Stem asset could not be saved", FailureCategory.PERMANENT) from exc
            assets.append(MediaAsset(
                uuid4(), job_id, MediaAssetType.STEM, target.storage_key, target.path.stat().st_size,
                stem_name=stem.name, media_format="flac",
            ))
        return assets

    @staticmethod
    def music_start(paths, *, threshold_db: float = -50.0, preroll: float = 0.02, limit: float = 120.0) -> float:
        """Seconds of leading silence shared by all stems: the first sample louder than the threshold
        in any of them, minus a short pre-roll so the attack is kept. Reads only up to the first sound."""
        threshold = 10 ** (threshold_db / 20)
        first = None
        for path in paths:
            try:
                with soundfile.SoundFile(path) as source:
                    block, read = source.samplerate // 4, 0
                    stop = min(source.frames, int(limit * source.samplerate), first if first is not None else source.frames)
                    while read < stop:
                        samples = source.read(min(block, stop - read), dtype="float32", always_2d=True)
                        if not len(samples):
                            break
                        loud = np.flatnonzero(np.abs(samples).max(axis=1) > threshold)
                        if loud.size:
                            first = read + int(loud[0]) if first is None else min(first, read + int(loud[0]))
                            break
                        read += len(samples)
                    rate = source.samplerate
            except (OSError, RuntimeError):
                continue  # a missing or unreadable stem does not decide the start
        return max(0.0, first / rate - preroll) if first is not None else 0.0

    def _files(self):
        """Regular files under the root; symbolic links are neither followed nor touched."""
        for folder, directories, names in os.walk(self.root):
            directories[:] = [name for name in directories if not Path(folder, name).is_symlink()]
            for name in names:
                path = Path(folder, name)
                if not path.is_symlink() and path.is_file():
                    yield path

    def plugin_folder(self, plugin_id: str, project_id: UUID | str) -> Path:
        if not _PLUGIN_ID.match(plugin_id):
            raise AdapterError("Invalid plugin id", FailureCategory.INVALID_INPUT)
        return self.plugins_root / plugin_id / str(UUID(str(project_id)))

    def plugin_file(self, plugin_id: str, project_id: UUID | str, name: str) -> Path:
        """A plugin's file by its own name: lowercase letters, digits, - and _, one extension; no folders."""
        if not _PLUGIN_FILE.match(name):
            raise AdapterError("Invalid plugin file name", FailureCategory.INVALID_INPUT)
        return self.plugin_folder(plugin_id, project_id) / name

    def plugin_files(self, plugin_id: str, project_id: UUID | str) -> dict[str, int]:
        """name → bytes of the plugin's files for the project."""
        folder = self.plugin_folder(plugin_id, project_id)
        if not folder.is_dir():
            return {}
        return {path.name: path.stat().st_size for path in sorted(folder.iterdir()) if path.is_file() and not path.is_symlink()}

    def save_plugin_file(self, plugin_id: str, project_id: UUID | str, name: str, data: bytes) -> None:
        target = self.plugin_file(plugin_id, project_id, name)
        try:
            target.parent.mkdir(parents=True, exist_ok=True)
            temporary = target.with_name(f".{target.name}.part")
            temporary.write_bytes(data)
            temporary.replace(target)
        except OSError as exc:
            if is_disk_full(exc):
                raise disk_full_error() from exc
            raise AdapterError("Plugin file could not be saved", FailureCategory.TRANSIENT) from exc

    def delete_plugin_file(self, plugin_id: str, project_id: UUID | str, name: str) -> None:
        try:
            self.plugin_file(plugin_id, project_id, name).unlink(missing_ok=True)
        except OSError as exc:
            raise AdapterError("Plugin file could not be deleted", FailureCategory.TRANSIENT) from exc

    def delete_plugin_files(self, *, plugin_id: str | None = None, project_id: UUID | str | None = None) -> None:
        """Every file of a removed plugin, or every plugin's files of a deleted project."""
        if plugin_id is not None:
            folders = [self.plugins_root / plugin_id] if _PLUGIN_ID.match(plugin_id) else []
        else:
            folders = [folder / str(UUID(str(project_id))) for folder in self.plugins_root.glob("*") if folder.is_dir()]
        for folder in folders:
            if folder.is_dir() and not folder.is_symlink():
                shutil.rmtree(folder)

    def disk_report(self, keys_in_use: set[str]) -> dict[str, int]:
        """Bytes used by projects (with their plugins' files), by files no project uses, and by temporary
        separation output."""
        protected = {self._index_path, self._index_path.with_suffix(".tmp")}
        report = {"projects_bytes": 0, "unused_bytes": 0, "temp_bytes": 0}
        for path in self._files():
            size = path.stat().st_size
            if path.is_relative_to(self.temp_root):
                report["temp_bytes"] += size
            elif path in protected or path.is_relative_to(self.exports_root):
                continue
            elif path.is_relative_to(self.plugins_root) or path.relative_to(self.root).as_posix() in keys_in_use:
                report["projects_bytes"] += size
            else:
                report["unused_bytes"] += size
        return report

    def save_export(self, wav: Path, title: str, kind: str, number: int | None = None) -> tuple[Path, int]:
        """A mix or a take as recorded, rendered by the page (a WAV file), as 16-bit FLAC in Exports/: «<title> —
        mix.flac» and «<title> — raw take.flac», then «… mix 2.flac» and «… raw take 2.flac»: a mix takes the first
        number free for both, its take is given that number. A file already there is never overwritten, the next
        number is used. Returns the file and its number (1: none in the name)."""
        if kind not in ("mix", "raw"):
            raise AdapterError("Invalid export kind", FailureCategory.INVALID_INPUT)
        try:
            info = soundfile.info(str(wav))
        except RuntimeError as exc:  # libsndfile's error for a file it cannot read
            raise AdapterError("The export is not a WAV file", FailureCategory.INVALID_INPUT) from exc
        if info.format != "WAV" or info.channels not in (1, 2) or not 8000 <= info.samplerate <= 192000 or info.frames < 1:
            raise AdapterError("The export is not a WAV file", FailureCategory.INVALID_INPUT)
        def named(what: str, at: int) -> Path:
            base = safe_filename(f"{title} — {what}")
            return self.exports_root / f"{base if at == 1 else f'{base} {at}'}.flac"
        number = number or 1
        while named("raw take", number).exists() or (kind == "mix" and named("mix", number).exists()):
            number += 1
        target = named("mix" if kind == "mix" else "raw take", number)
        partial = target.with_name(target.name + ".part")
        try:
            self.exports_root.mkdir(parents=True, exist_ok=True)
            with soundfile.SoundFile(str(wav)) as source, soundfile.SoundFile(
                partial, "w", source.samplerate, source.channels, "PCM_16", format="FLAC", compression_level=0.5
            ) as output:
                for block in source.blocks(_BLOCK_FRAMES, dtype="float32"):
                    output.write(block)
            os.replace(partial, target)
        except (OSError, RuntimeError) as exc:
            partial.unlink(missing_ok=True)
            if isinstance(exc, OSError) and is_disk_full(exc):
                raise disk_full_error() from exc
            raise AdapterError("The export could not be saved", FailureCategory.TRANSIENT) from exc
        return target, number

    def save_set_file(self, text: str, name: str) -> Path:
        """A set of songs to share (version 31) in Exports/: «<name>.audiostems», then «<name> 2.audiostems»…;
        a file already there is never overwritten."""
        base = safe_filename(name)
        number = 1
        while (target := self.exports_root / f"{base if number == 1 else f'{base} {number}'}.audiostems").exists():
            number += 1
        partial = target.with_name(target.name + ".part")
        try:
            self.exports_root.mkdir(parents=True, exist_ok=True)
            partial.write_text(text, encoding="utf-8")
            os.replace(partial, target)
        except OSError as exc:
            partial.unlink(missing_ok=True)
            if is_disk_full(exc):
                raise disk_full_error() from exc
            raise AdapterError("The set could not be saved", FailureCategory.TRANSIENT) from exc
        return target

    def clean_unused(self, keys_in_use: set[str]) -> int:
        """Delete files no project uses and all temporary output, then empty folders; return bytes freed.
        Callers must make sure no job is running (its unfinished files are not assets yet)."""
        protected = {self._index_path, self._index_path.with_suffix(".tmp")}
        freed = 0
        for path in list(self._files()):
            # shortcut: plugin files are never "unused" here, they go with their project or plugin (delete_plugin_files).
            if path in protected or path.is_relative_to(self.plugins_root) or path.is_relative_to(self.exports_root) or (
                not path.is_relative_to(self.temp_root) and path.relative_to(self.root).as_posix() in keys_in_use
            ):
                continue
            try:
                size = path.stat().st_size
                path.unlink()
                freed += size
            except OSError:
                logger.warning("Unused file could not be deleted", extra={"event": "storage_cleanup_skipped"})
        for folder, _directories, _names in sorted(os.walk(self.root), key=lambda item: len(item[0]), reverse=True):
            path = Path(folder)
            if path != self.root and path != self._index_path.parent and not path.is_symlink():
                try:
                    path.rmdir()  # only empty folders go
                except OSError:
                    pass
        return freed

    def delete_asset(self, storage_key: str, *, attempts: int = 3, pause: float = 0.3) -> None:
        """Delete one file and then its stem folder if that became empty. Windows refuses to delete a
        file that is still being read (the browser streaming a stem), so locked files are retried."""
        path = self.resolve_path(storage_key)
        if path.is_dir():
            raise AdapterError("Storage key points to a directory", FailureCategory.INVALID_INPUT)
        for attempt in range(attempts):
            try:
                path.unlink(missing_ok=True)
                break
            except PermissionError as exc:
                if attempt == attempts - 1:
                    raise AdapterError("Media asset could not be deleted", FailureCategory.TRANSIENT) from exc
                time.sleep(pause)
            except OSError as exc:
                raise AdapterError("Media asset could not be deleted", FailureCategory.TRANSIENT) from exc
        folder = path.parent
        if folder != self.stems_root and folder.is_relative_to(self.stems_root):
            try:
                folder.rmdir()  # only succeeds when empty
            except OSError:
                pass
