# Videos

Seats record clips and only write where they are: "Clip recorded: `~/clips/lorem.webm`". Under such a message the transcript shows a row for each `.webm` or `.mp4` it names. A click has the file brought from the seat's machine through the server and plays it over the window. Nothing is fetched before that: a clip is megabytes, and most are only mentioned.

## How it works

1. **Finding them.** `mediaPaths` in the core library reads the paths out of Claude's messages. In backticks a path may have spaces or be a bare file name; outside them it needs a slash and ends at a space. Web links, commands and code blocks are left out.
2. **Fetching.** `Api.seatMedia` (`POST /api/sessions/<id>/media`) has the seat's machine send the file to the server, which answers with its `url`, type and size. The app downloads it from there with its token. Which folders a machine gives files from is the machine's decision.
3. **Keeping.** `SeatVideos` keeps the files in `~/Library/Caches/<bundle id>/videos`, named by the server's id, which is that of the content. A download that is not whole is not kept. Over 500 MiB the least recently opened go, but none opened within the last hour, which may be playing. Signing out deletes them all.
4. **Playing.** macOS's own player opens no webm, its web view does. So `VideoPlayerView` plays every video in a `WKWebView`, in that view's own sandboxed process, on a local page that runs no scripts of its own, stores nothing, and may read only the folder of fetched videos.

A row belongs to its message. A clip made anew under the same name comes in a new message, and is fetched anew there.

If the operator has gone to another seat before the video has come, it does not pop up there; the next click plays it at once.

## Interface

| Control | Action |
|---|---|
| Row | Fetches and plays the video. Its help text is the path as the seat wrote it. |
| Row's context menu | `Save to Downloads`, once the video is here |
| Space | Pause and go on |
| Esc, the X, or a click beside the video | Close. The video stops, as it does when its window closes or the operator signs out. |
| Download icon | A copy in Downloads, shown in Finder, under a name that is free there |

Playing, seeking, volume and full screen are the web view's own controls.

## Failure modes and troubleshooting

The row says why in the server's words and can be clicked again.

| Text | Cause |
|---|---|
| `This file is outside the folders this machine shares.` | Not below an allowed folder of the machine, nor in the seat's own. |
| `There is no such file on this machine.` | Deleted or moved since, or the path is not complete. |
| `This machine's Claudiverse service is too old to send files.` | Update the host agent (0.25 or newer). |
| `This file is too large. The limit is 50 MB.` | Fetch it another way. |
| `The download was cut off.` | The connection broke. Click again. |
| `This Mac cannot play this video. You can still save it.` | Shown in the player: damaged, or a codec macOS lacks. |

## Related pages

- [Images](images.md)
- [Transcript](transcript.md)
- Server: [App builds and seat files](https://github.com/Promises/claudiverse/blob/main/docs/reference/server/app-builds-and-seat-files.md)

## Source

- `macos/Claudiverse/SeatVideos.swift`
- `macos/Claudiverse/VideoViews.swift`
- `core/src/commonMain/kotlin/dev/claudiverse/core/Media.kt`
