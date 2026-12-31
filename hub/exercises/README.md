# The list of exercises

| File | From | License |
| --- | --- | --- |
| `free-exercise-db.json` | [free-exercise-db](https://github.com/yuhonas/free-exercise-db) | Public domain ([Unlicense](https://unlicense.org/)) |
| `wger.json` | [wger](https://wger.de), by the authors named in each entry | [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) or CC0, as each entry says |
| `own.json` | Written for Vis Omega | [CC0](https://creativecommons.org/publicdomain/zero/1.0/) |

The first two are made by [`import-exercises.mjs`](../../scripts/import-exercises.mjs), so don't edit
them by hand. It keeps only some of wger's exercises, and turns their formatting and videos into plain
text. A changed `wger.json` has to stay under the same license.

`own.json` holds what is changed on top: names, other names, muscle groups, and descriptions to find
an exercise by. The phone app shows where each text comes from, who wrote it, and its first name if it
was changed here.
