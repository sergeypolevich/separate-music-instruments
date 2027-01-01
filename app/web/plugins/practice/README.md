# Practice

Play your part along with the song and record yourself. Your waveform runs under the original part's, and you can listen to your last take along with the song.

## How to use

1. Press the target button in the row of the part you play (before S and M). Mute that part with M if you want to replace it.
2. A row **You** appears right under it. Its buttons, on the right of its left side: record and the latency.
3. Measure the latency once (see below).
4. Press record, then ▶, and play. Pausing, or pressing record again, ends the take. While record is on, your last take is not heard and not drawn: the lane shows only what you record now.
5. Your last take plays along with the song like any part, at every speed in its own pitch; M on the **You** row mutes it. It is raised to the loudness of the part you play, and a limiter keeps it from clipping. The button with two arrows on the **You** row turns on a compressor, which evens out loud and quiet notes (off until you press it, kept with the project).
6. When a take ends, it is checked against the part you play (see below).
7. Once there is a take, the button in the top right corner of its waveform saves two FLAC files to `Music/Exports` in the Einspila folder: the song with your take as you hear it now, and only what you recorded (as recorded: not raised, no compressor, no EQ, in time with the song). The folder opens with the file selected.

Choose the audio input in Settings → Plugins → Practice.

## How your take went

Each take is compared with the part you practise, note by note: when you played each note, whether it was the right note, and which notes you left out.

- Under your waveform: **On time** (the share of your notes on time), **Right notes** (the share with the right pitch; an octave up or down counts as right) and **All played** (the share of the part's notes you played).
- Your waveform is coloured by note: green on time, yellow a little off, red off; an empty red ring marks a note of the part you did not play. For a bass, guitar or keys "on time" means within 30 ms, a little off within 60 ms (drums 20 and 40, vocals 40 and 80), at the speed you played.
- A note that the part does not show (an extra pluck) is judged against the beat, as the player around it plays, never counted as wrong. The beats are moved to the drummer's hits within 30 ms.
- Tap your waveform: the bar under it shows how many notes were on time, how early or late they were on average, which notes were missed and which were wrong (played F2, expected E2). **Loop** plays that bar and the next over and over. Zoomed out, a tap takes four bars.
- If the whole take is early or late by about the same, it says so: "Everything is on average 40 ms late. Measure the latency again". Press it to measure.
- The list button on the **You** row opens your takes: the numbers of the take shown, three stretches to work on and each song section's share on time (each with **Loop**), and every take of this part with its date, speed and numbers, and a line of how your on time went over them. Tap a take to show it; ★ keeps it when older takes make room.

A take is checked on this device; a long one takes a few seconds on a computer and longer on a phone. The checking is a best guess: on a quiet or noisy recording it can miss notes or find ones that are not there.

## Practice time and progress

While the plugin is on, it counts how long the song plays each day, and how much of that you record. The chart button in the header opens **Progress**:

- **Practice time** per day over the last 30 days, or per week over the last 12 (**Days** / **Weeks**), playing and recording in two colours. Point at a bar for its minutes.
- How many days in a row you have practised, and 12 weeks of days, darker for more minutes.
- **How your takes went**: on time, right notes and all played of every checked take, oldest first, for this song or all songs.

This stays on your device and is never sent.

## Measuring the latency

The latency is the time from a sound in the headphones to its coming back through your input. Measured once, it puts what you play where you played it.

1. Plug in as you play: the instrument (or microphone) into the input you chose, wired headphones into the output. Wireless headphones cannot be measured.
2. Hold one earcup against the pickup of your instrument (or against the microphone), the volume as you play.
3. Press the stopwatch button, then **Start**, and keep still. Clicks play one at a time; when the last ones agree, it says **Stable** and keeps the result for this input and output.

Measure again after changing the input, the output or the headphones. The result is kept for this input and output by their names; for a pair never measured, the last result is used.

To correct it, use **Adjust by hand** under the result: −1 / +1 ms or type the value. Each change is saved at once and moves your last take with it.

## Good to know

- The input is taken without echo cancelling, noise suppression or automatic gain.
- At 100 % speed your take lines up with the song most exactly. At other speeds the song is stretched, which blurs note starts by 10–20 ms.
- Takes are kept as WAV files, up to 100 MB per project; the oldest go first, except those kept with ★. They are deleted with the project or the plugin.

## Permissions

- **Records from your audio input.**
- **Runs an analysis on this computer:** the song's beats, to judge notes the part does not show, and its sections.
- **Changes what is played:** **Loop** plays a bar or a stretch over and over.
- With your audio input it also keeps your practice time (see above).
