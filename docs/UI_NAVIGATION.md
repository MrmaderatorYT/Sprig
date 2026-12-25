# Navigation and beginner layout

Work after 0.3 Preview, on branch `worktree-ui-beginner-ia` from `f714f17`. Released in 0.4 Preview. This part did not change the network core, `SprigApp` or `CaptureVpnService`; the proxy changes for the built-in browser are described in [BROWSER.md](BROWSER.md#page-loading-after-03-preview-not-released).

The screens follow the information architecture that desktop web-testing proxies use: a dashboard, the target, the proxy, then the attack tools. Sprig keeps its own palette, glyphs and names; no third-party colours, logos or artwork are used.

## Destinations

| Destination | Contents | Where it was before |
| --- | --- | --- |
| **Overview** | Capture card, request/transfer/waiting counters, a five-step "Getting started" checklist | Traffic tab |
| **Target** | Site map (passive, built from history) and the HTTPS host scope | Site map under Tools, scope under Settings |
| **Proxy** | Sub-tabs: HTTP history, Intercept, WebSockets, Match and replace | Traffic tab, Intercept tab, two Tools cards |
| **Repeater** | Request and response | Repeater tab |
| **Intruder**, **Scanner** | Their own screens, unchanged | Tools cards |
| **Tools** | Catalog grouped by task; inline Decoder and payload runner | Tools tab (15 ungrouped cards) |
| **Settings** | System proxy, CA, capture switches, apps, projects, export, about | Settings tab |

- **Phone** (content width below 600 dp): bottom bar with five items: Overview, Proxy, Target, Repeater, Tools. Settings is the gear in the top bar. Intruder and Scanner open from Tools, from Repeater and from a request in history.
- **Tablet or landscape** (600 dp and wider): a navigation rail with seven items: Overview, Target, Proxy, Repeater, Intruder, Scanner, Tools. Settings is the gear in the rail header. Collaborator is in Tools → Attack and test, because the collapsed rail shows at most seven items (Material 1.13 `getCollapsedMaxItemCount()`).
- The rail is 80 dp wide, or wider when the longest label needs it at the current language and font scale (up to 128 dp); a label longer than that wraps to a second line.
- The rail is also attached to the tool screens (Intruder, Scanner, Collaborator, WebSocket, Match and replace, Site map, Projects, Diagnostics, Browser and the screens built with `SprigViews.screen`). The item of the area the screen belongs to is shown as selected.

`SprigNavigation` builds both bars. Moving between screens uses `FLAG_ACTIVITY_REORDER_TO_FRONT`, so a running Intruder attack or scan is not finished when the user goes to another destination. `MainActivity` receives the destination in the `com.ccs.sprig.destination` extra, applies it once and removes it, so recreation restores the page saved in the instance state instead.

With the rail, Intruder and Scanner are sections like Proxy or Repeater, so their headers have no close button. On a phone, where these screens have no rail, the close button stays.

With the rail, switching sections has no window animation, so the rail stays in place like a page change inside the main window:
- `SprigNavigation.start` adds `FLAG_ACTIVITY_NO_ANIMATION` for rail switches and for "Send to Intruder/Scanner/Repeater".
- From API 34, every screen with the rail also calls `overrideActivityTransition(…, 0, 0)` for opening and closing. This covers screens opened by other buttons and the back gesture.
- Before API 34, only `SprigNavigation.start` switches are instant; other screens keep the system animation. This path is not device-verified.

While Settings is open no item is checked. Material still reports the last item as selected, so tapping it arrives as a reselect; the reselect listener therefore navigates too, and each host ignores a tap on the page it already shows.

## Layout on wide screens

- **Proxy → HTTP history**: list and the selected request/response side by side (from about 700 dp of content width). The selected row has a 2 dp outline. On phones the request opens in a dialog as before.
- **Request actions**: Send to Repeater, Send to Intruder, Send to Scanner and Copy are chips directly in the request view; the nested "Send to…" dialog is gone. Actions stay disabled when no complete HTTP request was captured or the body may be incomplete.
- **Repeater**: request on the start side, response on the end side, each with a heading and its own scroll.
- **Target**: site map on the start side, scope editor on the end side. Phones show a scope summary line and an "Edit scope" dialog.
- **Tools**: one to three columns depending on width.
- **Overview**: capture card and counters on the start side, the checklist on the end side.

## Help for beginners

- Every catalog entry (`ToolCatalog`) has what it does, when to use it and a marker: "Passive · sends nothing", "Sends requests" or "On this device". The Tools page shows them as cards; tool screens have a "?" button with the same text.
- The Overview checklist marks steps from real state: capture running or history not empty; history not empty; a Repeater tab has a response; scope not empty. The certificate step is optional and has no mark. Marks refresh with the existing one-second status ticker; nothing starts by itself.
- Empty states name the next step and offer it as a button: the empty history offers "Open browser" and "Start capture" (the latter hides while capture runs); the empty Target page offers "Open browser".
- All new text exists in English and Ukrainian, including plurals.

## Removed or moved

- The quick inline Comparer on the Tools page was removed. It duplicated the Comparer screen, which compares words, lines or bytes off the main thread. Fifteen strings that the reworked pages no longer use were removed in both locales.
- The scope card moved from Settings to Target. Settings now links to it.

## Known limits

- `BrowserActivity` handles configuration changes itself, so it decides at creation whether it shows the rail. Rotating the browser between phone and tablet widths keeps the first choice until the screen is reopened.
- Intruder, Scanner and the other tools stay separate activities. They are not panes of the main window.
- Robolectric checks layout and navigation at fixed sizes. The tablet was checked on a device in both orientations, at font scale 1.3 and with the keyboard; TalkBack and a phone device were not.

## Checks

Recorded in [VALIDATION.md](VALIDATION.md#навігація-й-інтерфейс-для-початківців).
