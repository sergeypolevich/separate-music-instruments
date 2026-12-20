# Song sections

Finds the parts of the song (intro, verses, chorus, bridge, solo, outro) and shows them as coloured blocks in a row over the tracks, so you can see where you are and jump to a part.

## How to use

1. Press **Find sections** in the plugins' row under the player. It takes about a minute and a half on a computer; the button shows the progress.
2. The parts appear over the tracks, one colour per kind of part; repeated verses are numbered.
3. Click a part to jump to its start.
4. A part is named wrong, for example the chorus is called a verse? Double-click it, type the right name and press Enter. Esc cancels, an empty name brings back the one that was found.
5. The **Sections** button hides and shows the row.

## Good to know

- The parts are found on this computer from all the stems, by the All-In-One music structure model (Taejun Kim and Juhan Nam, 2023, MIT license). Its eight small models (11 MB in all) are downloaded from Hugging Face the first time and checked. A phone carries two of them in the app and downloads nothing; it takes a few minutes there, and the result is close to the computer's but not always the same.
- When the song's beats are known, each boundary sits on the nearest bar.
- The model knows intro, verse, chorus, bridge, instrumental, solo, break and outro, but not a pre-chorus: one often comes out as a chorus or a verse. It learned from Western pop, so other music can come out worse; your names fix that.
- Your names are kept with the project, and go into a shared set of songs if you share your changes.

## Permissions

- **Runs an analysis on this computer:** finding the parts.
