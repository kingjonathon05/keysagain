# MIDI Song Search — Feature Plan

Dec 6, 2026 · @Jonathon King

## Overview

**Find Notes** is a feature of the piano app that finds a MIDI (or sheet music) file for any song, lets you preview it, and saves it ready to practise. It has three tabs:

- **Search:** type a song or artist and get matching files from several sources, best match first.
- **Library:** every file you've saved, ready to open in the practice studio.
- **Spotify:** the playlists and songs you pick, sorted by how often you listen, each with a "find notes" status, plus a one-tap "find all" that searches them in the background.

The search runs on the backend on your Mac Studio, so the phone only shows results and downloads the file you pick.

## Where files come from

Six free sources are searched automatically (BitMidi is off by default because its robots.txt blocks its files); MuseScore is link-out only. None of the free sites has an official API, so the backend reads their public search pages, which can break when a site changes its layout.

| Source | What it has | How the app uses it |
| --- | --- | --- |
| [BitMidi](https://bitmidi.com) | 113,000+ MIDI files, all genres, free | Automatic search and download |
| [FreeMidi.org](https://freemidi.org) | 25,000+ MIDI files, mostly pop and rock, free | Automatic search and download |
| [MidiWorld](https://www.midiworld.com) | General MIDI library, free | Automatic search and download |
| [VGMusic](https://www.vgmusic.com) | Video game music, free | Automatic search and download |
| [Mutopia Project](https://www.mutopiaproject.org) | About 1,700 freely licensed classical pieces, MIDI plus sheet music | Automatic search; preferred for classical |
| [Midis101](https://midis101.com) | Large free collection of user-uploaded MIDI files, mostly pop and rock | Automatic search and download (added Dec 7, 2026) |
| [MuseScore](https://musescore.com) | Best piano arrangements | Opens the search page; you download yourself (needs an account and often a paid Pro plan) |
| Your own audio file | Any recording you own | Fallback: the app transcribes it into notes |

Personal-use rules the backend follows:

- Check each site's terms and robots rules before turning it on; every source can be switched off in settings.
- Slow and polite: one request at a time per site, results cached for 30 days.
- Files are kept in your library only, never shared or re-published.

Most free files of popular songs are fan-made and unlicensed. For personal practice that's a grey area, which is why MuseScore stays link-out.

Sources: [Musician Wave on FreeMidi](https://www.musicianwave.com/?p=4393), [MIDINation on BitMidi](https://midination.com/?p=7086), [EduTech Wiki on Mutopia](https://edutechwiki.unige.ch/en/Digital_music_library), [MuseScore forum on Pro downloads](https://musescore.org/en/comment/934712)

## Search tab

Type a song, artist or both, and results from every source arrive in one list, best match first.

- **Search box** with suggestions from your history and your Spotify songs.
- **Filters:** source, piano-only, difficulty (easy, medium, hard), has both hands.
- **Each result shows:** title, artist, source, length, number of instruments, a difficulty estimate, and a match score.
- **Preview:** tap to hear it through the app's piano (or the keyboard's speakers), with a falling-notes preview of the first 30 seconds.
- **Save:** one tap downloads it to the Library. If it has several instruments, you pick which track is the piano part (or let the app pick the melody and chords).
- **Nothing found:** the app offers the MuseScore search page and the audio-file transcription fallback.
- Results stream in as each source answers, so a slow site doesn't hold up the list.

## Library tab

Every saved file, stored on the phone and backed up to the Mac Studio, ready to open in the practice studio.

- **Views:** all songs, by artist, by difficulty, recently played, favourites.
- **Each song shows:** source, difficulty, your best score, last practised, and whether an easier arrangement exists.
- **Versions:** keep several files for one song (for example a BitMidi and a FreeMidi version) and mark one as preferred.
- **Edit:** rename, pick the piano track, set the key or tempo, trim to a section, or delete.
- **Arrange:** create easy, medium and full versions with the app's arrangement simplifier.
- **Import:** add your own MIDI, MusicXML or audio files.
- **Sync:** the library syncs through the backend, so the phone and tablet show the same songs.

## Spotify tab

The Spotify playlists and songs you choose, sorted by how often you listen, each marked with whether a file has been found, so you can go from "songs I love" to "songs I can practise" in one tap.

- **Your picks only:** choose which playlists to follow and add single songs one at a time; nothing else from Spotify appears. Followed playlists are checked daily for new songs.
- **Sorted by how often you listen:** Spotify doesn't share play counts, so the order comes from Spotify's own top-tracks ranking (switchable between the last 4 weeks, 6 months or all time), with recently played as a tie-breaker. Songs outside your top tracks sit below, newest first. This relies on Spotify still allowing those two lists for personal apps.
- **Status per song:** found and saved, found (needs a look), not found, or not searched yet.
- **Find all:** searches every song you've picked in the background on the Mac Studio, a few at a time, and notifies you when done.
- **Auto-save:** the best match saves to your Library automatically when it scores 85 or more.
- **Review queue:** songs scoring under 85 line up for a quick listen-and-confirm.
- **Hide:** skip songs you don't want to learn, so they stop appearing.

## Matching and quality checks

Every candidate file gets a match score out of 100. Only files that pass the quality checks are shown, and the auto-save rule only fires on scores of 85 or more (adjustable).

| Check | What it looks at | Weight |
| --- | --- | --- |
| Title match | Fuzzy match after removing extras such as "Remastered", "feat.", brackets and punctuation | 40 |
| Artist match | Artist name in the file's title, file name or source listing | 20 |
| Length match | File length against the Spotify track length, where Spotify provides it | 15 |
| Piano-friendly | Has a piano track, or a clear melody and chord track | 15 |
| Source quality | Mutopia and BitMidi ranked slightly above the others; adjustable | 10 |

Quality checks (fail = hidden):

1. The file opens and is valid MIDI.
2. It has at least 30 seconds of notes and isn't drums only.
3. Notes fall within your keyboard's range (set by the key-range calibration), or can be moved by an octave to fit.
4. Exact duplicates of a file already found are merged.

Each passing file also gets a **difficulty estimate** from note speed, chord size, hand span and range, so results and the Library can show easy, medium or hard.

## How it fits together

&#91;embedded content: song to saved file · two entry points, one check\]

Searches and Spotify songs go through the same sources and checks; you pick from search results, while Spotify matches scoring 85 or more save automatically and the rest wait for a quick confirm.

## Data model and build plan

The feature adds four tables, shared by the phone and the backend.

| Entity | Key fields |
| --- | --- |
| SearchResult | query, source, title, artist, file URL, length, track count, match score, difficulty, cached until |
| LibrarySong | title, artist, preferred file, piano track, difficulty, favourite, Spotify track id |
| SongFile | library song, source, original URL, local path, file hash, arrangement level |
| SpotifyMatch | Spotify track id, status (found, review, not found, hidden), best result, last searched |

Build steps:

1. **Source connectors on the backend:** one small connector per site that searches and returns results in a common format, each with its own on/off switch and polite rate limit.
2. **File checker and scorer:** reads each candidate MIDI and applies the checks and match score.
3. **Search API:** streams results to the app as each source answers; caches by query.
4. **Search tab and preview player** in the app.
5. **Library tab** with versions, editing, arranging and sync.
6. **Spotify tab** with the background "find all" job, review queue and daily pickup of new liked songs.
7. **MCP tools** so Claude and Hermes can search, save and list songs ("find a MIDI for every song on my Chill playlist").

## Open questions

- [ ] Auto-save: decided, save automatically on scores of 85 or more.
- [ ] Find all: decided, only the playlists and songs you pick.
- [ ] Sources: decided, keep all five free sources plus the MuseScore link.
