import test from "node:test";
import assert from "node:assert/strict";
import { SET_FORMAT, SetFileError, findSong, readSetFile, setFile, songEntry } from "../web/sets.mjs";

const youtube = { input_type: "search_query", input_value: "Artist — Song", source_id: "dQw4w9WgXcQ", title: "Artist - Song (Official)", name: "Warm-up" };
const pending = { input_type: "search_query", input_value: "Never found", source_id: null, title: null, name: null };
const own = { input_type: "local_file", input_value: "0123456789abcdef.flac/My take.flac", source_id: "0123456789abcdef", title: "My take", name: null };
const oldPhone = { input_type: "local_file", input_value: "0000000000000000.mp3/Old.mp3", source_id: null, title: "Old", name: null };

test("a set file keeps names, links, fingerprints and work, and reads back the same", () => {
  const songs = [songEntry(youtube, { chords: { edits: { "1.5": "Am" } } }), songEntry(pending), songEntry(own), songEntry(oldPhone)];
  assert.deepEqual(songs[0], { title: "Artist - Song (Official)", name: "Warm-up", youtube: "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
    query: null, file: null, work: { chords: { edits: { "1.5": "Am" } } } });
  assert.deepEqual([songs[1].youtube, songs[1].query, songs[1].title], [null, "Never found", "Never found"]);
  assert.deepEqual(songs[2].file, { hash: "0123456789abcdef", name: "My take.flac" });
  assert.deepEqual(songs[3].file, { hash: null, name: "Old.mp3" });  // a phone before version 31 did not hash
  const text = JSON.stringify(setFile("Rehearsal", songs));
  assert.equal(JSON.parse(text).format, SET_FORMAT);
  assert.deepEqual(readSetFile(text), { name: "Rehearsal", songs });
  assert.ok(!/audio|samples|stem/i.test(Object.keys(songs[0]).join()));
});

test("a song of the file is found by its video, its file or its search, else it is missing", () => {
  const library = [{ ...pending, project_id: "p1" }, { ...own, project_id: "p2" }, { ...youtube, project_id: "p3" }];
  const [video, search, file] = [songEntry(youtube), songEntry(pending), songEntry(own)];
  assert.equal(findSong(video, library).project_id, "p3");
  assert.equal(findSong(search, library).project_id, "p1");
  assert.equal(findSong(file, library).project_id, "p2");
  const link = { input_type: "video_url", input_value: "https://www.youtube.com/watch?v=dQw4w9WgXcQ", source_id: null, project_id: "p4" };
  assert.equal(findSong(video, [link]).project_id, "p4");  // queued from a link, not resolved yet
  assert.equal(findSong(songEntry(oldPhone), library), null);  // no fingerprint: chosen by hand
  assert.equal(findSong(video, [{ ...own, source_id: "dQw4w9WgXcQ", project_id: "p5" }]), null);  // a file is not a video
});

test("a broken, hostile or newer file is refused as a whole", () => {
  const good = setFile("Set", [songEntry(youtube)]);
  const refused = (change, code = "not_a_set") => {
    const file = structuredClone(good);
    change(file);
    assert.throws(() => readSetFile(typeof file === "string" ? file : JSON.stringify(file)), (error) => error instanceof SetFileError && error.code === code);
  };
  assert.throws(() => readSetFile("{not json"), SetFileError);
  assert.throws(() => readSetFile("x".repeat((1 << 20) + 1)), SetFileError);
  refused((f) => { f.format = "something"; });
  refused((f) => { f.version = 2; }, "newer");
  refused((f) => { f.version = "1"; });
  refused((f) => { f.name = "   "; });
  refused((f) => { f.name = "x".repeat(201); });
  refused((f) => { f.songs = {}; });
  refused((f) => { f.songs = Array(501).fill(f.songs[0]); });
  refused((f) => { f.songs[0].youtube = "https://evil.example/watch?v=dQw4w9WgXcQ"; });
  refused((f) => { f.songs[0].youtube = "javascript:alert(1)"; });
  refused((f) => { f.songs[0].query = "also a search"; });  // two ways to find one song
  refused((f) => { f.songs[0].youtube = null; });  // none
  refused((f) => { f.songs[0].file = { hash: "../../etc", name: "x" }; f.songs[0].youtube = null; });
  refused((f) => { f.songs[0].work = { "../trim": {} }; });
  refused((f) => { f.songs[0].work = { trim: [1, 2] }; });
  refused((f) => { f.songs[0].work = { chords: { big: "x".repeat(70000) } }; });
  refused((f) => { f.songs[0] = "song"; });
  // Unknown fields of the same version are ignored; texts are tidied.
  const extra = structuredClone(good);
  Object.assign(extra, { comment: "hi" });
  extra.songs[0].title = "  Artist  -  Song ";
  assert.equal(readSetFile(JSON.stringify(extra)).songs[0].title, "Artist - Song");
});
