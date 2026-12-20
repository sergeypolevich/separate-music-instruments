// A set of songs shared as a file (version 31): its name, its songs' names, YouTube links and file fingerprints, and
// the user's changes (edited chords, trim, EQ); never audio. A received file is untrusted: readSetFile checks all of it.

export const SET_FORMAT = "audiostems-set";
export const SET_VERSION = 1;
const MAX_CHARS = 1 << 20;
const MAX_SONGS = 500;
const MAX_WORK_CHARS = 64 * 1024;  // as the server's limit for one plugin's data
const VIDEO = /^[A-Za-z0-9_-]{11}$/;
const YOUTUBE = /^https:\/\/www\.youtube\.com\/watch\?v=([A-Za-z0-9_-]{11})$/;
const HASH = /^[0-9a-f]{16}$/;
const PLUGIN = /^[a-z0-9-]{1,40}$/;

export class SetFileError extends Error {
  constructor(code) {
    super(code);
    this.code = code;  // "not_a_set" or "newer"
  }
}

// One song of the file: a YouTube song by its link (or its search while it was never found), the user's own file by
// the first 16 hex digits of its SHA-256 (as its project is named) and its name; work: plugin id -> that plugin's data.
export function songEntry(project, work = {}) {
  const local = project.input_type === "local_file";
  const [token = "", ...name] = local ? project.input_value.split("/") : [];
  const hash = token.split(".")[0];
  const video = !local && VIDEO.test(project.source_id || "") ? project.source_id : null;
  return {
    title: project.title || project.input_value,
    name: project.name || null,
    youtube: video && `https://www.youtube.com/watch?v=${video}`,
    query: local || video ? null : project.input_value,
    file: local ? { hash: HASH.test(hash) && !/^0+$/.test(hash) ? hash : null, name: name.join("/") } : null,
    work,
  };
}

export function setFile(name, songs) {
  return { format: SET_FORMAT, version: SET_VERSION, name, songs };
}

const plain = (value) => typeof value === "object" && value !== null && !Array.isArray(value);
const words = (value, limit) => (typeof value === "string" && value.length <= limit ? value.replace(/\s+/g, " ").trim() : "");

// The file's name and songs, each field checked; anything else in it throws SetFileError.
export function readSetFile(text) {
  const fail = (code = "not_a_set") => { throw new SetFileError(code); };
  if (typeof text !== "string" || text.length > MAX_CHARS) fail();
  let file;
  try {
    file = JSON.parse(text);
  } catch (_error) {
    fail();
  }
  if (!plain(file) || file.format !== SET_FORMAT || !Number.isInteger(file.version) || file.version < 1) fail();
  if (file.version > SET_VERSION) fail("newer");
  const name = words(file.name, 200);
  if (!name || !Array.isArray(file.songs) || file.songs.length > MAX_SONGS) fail();
  const songs = file.songs.map((song) => {
    if (!plain(song)) fail();
    const title = words(song.title, 300);
    const own = song.name == null ? null : words(song.name, 200) || fail();
    const youtube = song.youtube == null ? null : YOUTUBE.test(song.youtube) ? song.youtube : fail();
    const query = song.query == null ? null : words(song.query, 500) || fail();
    let file = null;
    if (song.file != null) {
      if (!plain(song.file) || !(song.file.hash === null || HASH.test(song.file.hash))) fail();
      file = { hash: song.file.hash, name: words(song.file.name, 255) || fail() };
    }
    if (!title || [youtube, query, file].filter(Boolean).length !== 1) fail();  // exactly one way to find it
    const work = {};
    if (song.work != null) {
      if (!plain(song.work) || Object.keys(song.work).length > 20) fail();
      for (const [plugin, data] of Object.entries(song.work)) {
        if (!PLUGIN.test(plugin) || !plain(data) || JSON.stringify(data).length > MAX_WORK_CHARS) fail();
        work[plugin] = data;
      }
    }
    return { title, name: own, youtube, query, file, work };
  });
  return { name, songs };
}

// The library's project for a song of the file, or null: the same YouTube video, the same file, or the same search.
export function findSong(song, projects) {
  const video = song.youtube?.match(YOUTUBE)?.[1];
  return projects.find((p) => video && p.input_type !== "local_file" && (p.source_id === video || p.input_value === song.youtube))
    || projects.find((p) => song.file?.hash && p.input_type === "local_file" && p.input_value.startsWith(`${song.file.hash}.`))
    || projects.find((p) => song.query && p.input_type === "search_query" && p.input_value === song.query)
    || null;
}
