from pathlib import Path

import pytest

from audio_stems.config import Settings, data_home, default_storage_root, move_legacy_storage


def test_settings_defaults_preserve_current_cli_behavior(tmp_path, monkeypatch):
    monkeypatch.setattr(Path, "home", lambda: tmp_path)
    settings = Settings.load(environ={}, dotenv_path=tmp_path / "missing.env")

    assert settings.storage_root == tmp_path / "Einspila" / "Music"
    assert settings.temp_root == settings.storage_root / "_demucs_temp"
    assert settings.retry_count == 3
    assert settings.retry_delays == (3.0, 6.0)
    assert settings.model_name == "hdemucs_mmi"
    assert settings.model_device == "auto"
    assert settings.log_level == "INFO"
    assert settings.log_max_bytes == 10 * 1024 * 1024
    assert settings.log_backup_count == 5
    assert settings.api_port == 8000
    assert settings.api_host == "127.0.0.1"  # this computer only


def test_dotenv_values_load_and_process_environment_takes_precedence(tmp_path):
    env_file = tmp_path / ".env"
    env_file.write_text(
        "AUDIO_STEMS_LOG_LEVEL=DEBUG\n"
        "AUDIO_STEMS_RETRY_COUNT=4\n"
        "AUDIO_STEMS_MODEL_DEVICE='cpu'\n",
        encoding="utf-8",
    )

    settings = Settings.load(
        environ={"AUDIO_STEMS_RETRY_COUNT": "2"},
        dotenv_path=env_file,
    )

    assert settings.log_level == "DEBUG"
    assert settings.retry_count == 2
    assert settings.model_device == "cpu"  # quoted .env values are unquoted


@pytest.mark.parametrize(
    "environment",
    [
        {"AUDIO_STEMS_LOG_LEVEL": "TRACE"},
        {"AUDIO_STEMS_RETRY_COUNT": "0"},
        {"AUDIO_STEMS_LOG_MAX_BYTES": "not-an-integer"},
        {"AUDIO_STEMS_ALLOWED_SOURCE_HOSTS": "youtube.com/path"},
        {"AUDIO_STEMS_API_PORT": "0"},
        {"AUDIO_STEMS_API_PORT": "not-a-port"},
    ],
)
def test_invalid_settings_are_rejected(environment, tmp_path):
    with pytest.raises(ValueError):
        Settings.load(environ=environment, dotenv_path=tmp_path / "missing.env")


def test_api_port_can_be_overridden_for_isolated_local_runs(tmp_path):
    settings = Settings.load(
        environ={"AUDIO_STEMS_API_PORT": "8123"},
        dotenv_path=tmp_path / "missing.env",
    )

    assert settings.api_port == 8123


def test_media_folder_moves_from_youtube_audio_to_music_once_and_only_by_default(tmp_path):
    base = tmp_path / "Einspila"
    legacy, music = base / "YouTube Audio", base / "Music"
    (legacy / "Stems" / "Song").mkdir(parents=True)
    (legacy / "Song.webm").write_bytes(b"audio")
    no_env = tmp_path / "missing.env"

    assert default_storage_root(tmp_path) == legacy  # not moved yet: the app keeps using it
    configured = {"AUDIO_STEMS_STORAGE_ROOT": str(legacy)}
    assert move_legacy_storage(home=tmp_path, environ=configured, dotenv_path=no_env) is False
    assert legacy.is_dir()  # a configured root is never moved

    assert move_legacy_storage(home=tmp_path, environ={}, dotenv_path=no_env) is True
    assert (music / "Song.webm").read_bytes() == b"audio" and (music / "Stems" / "Song").is_dir()
    assert not legacy.exists() and default_storage_root(tmp_path) == music
    assert move_legacy_storage(home=tmp_path, environ={}, dotenv_path=no_env) is False  # nothing left to move

    legacy.mkdir()  # both exist: nothing is merged or overwritten
    assert move_legacy_storage(home=tmp_path, environ={}, dotenv_path=no_env) is False
    assert legacy.is_dir() and (music / "Song.webm").exists() and default_storage_root(tmp_path) == music


def test_media_folder_in_use_keeps_its_old_name(tmp_path, monkeypatch, capsys):
    legacy = tmp_path / "Einspila" / "YouTube Audio"
    legacy.mkdir(parents=True)

    def locked(*_args):
        raise PermissionError("in use")

    monkeypatch.setattr("audio_stems.config.os.replace", locked)
    assert move_legacy_storage(home=tmp_path, environ={}, dotenv_path=tmp_path / "missing.env") is False
    assert legacy.is_dir() and default_storage_root(tmp_path) == legacy
    assert "using the old folder" in capsys.readouterr().out


def test_the_data_folder_moves_from_audio_stems_to_einspila_with_everything_in_it(tmp_path):
    old, new, no_env = tmp_path / "Audio Stems", tmp_path / "Einspila", tmp_path / "missing.env"
    (old / "YouTube Audio").mkdir(parents=True)
    (old / "audio_stems.db").write_bytes(b"db")
    assert data_home(tmp_path) == old and default_storage_root(tmp_path) == old / "YouTube Audio"
    named = {"AUDIO_STEMS_DATABASE_URL": f"sqlite:///{(old / 'audio_stems.db').as_posix()}"}
    assert move_legacy_storage(home=tmp_path, environ=named, dotenv_path=no_env) is True  # only YouTube Audio → Music
    assert old.is_dir() and not new.exists() and (old / "Music").is_dir()  # a setting names the old folder: it stays

    new.mkdir()  # empty, made by hand: replaced
    assert move_legacy_storage(home=tmp_path, environ={}, dotenv_path=no_env) is True
    assert not old.exists() and (new / "audio_stems.db").read_bytes() == b"db" and data_home(tmp_path) == new
    assert default_storage_root(tmp_path) == new / "Music"

    (old / "Music").mkdir(parents=True)  # both have files: nothing is merged or overwritten
    assert move_legacy_storage(home=tmp_path, environ={}, dotenv_path=no_env) is False
    assert old.is_dir() and data_home(tmp_path) == new


def test_the_app_can_listen_on_the_network_only_when_asked(tmp_path):
    load = lambda value: Settings.load(environ={"AUDIO_STEMS_API_HOST": value}, dotenv_path=tmp_path / "missing.env")
    assert load("0.0.0.0").api_host == "0.0.0.0"
    for wrong in ("192.168.1.14", "everywhere"):  # the launcher checks and opens 127.0.0.1, which 0.0.0.0 includes
        with pytest.raises(ValueError):
            load(wrong)
