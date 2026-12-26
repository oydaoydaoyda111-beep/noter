# Android note widget

**Why:** read a chosen note on the home screen and open it with one tap.

**Behavior**
- Adding the Noter widget opens a searchable list of all notes; choosing one places it.
- The widget shows the title and the start of the text. Tapping opens that note in Noter.
- One note per widget, any number of widgets, resizable. Where the launcher supports it (Android 12+), touch and hold to choose another note.
- Text refreshes when Noter loads or saves the workspace. A missing note is reported on the widget.

**Not included:** pinning inside Noter, editing from the widget, background sync, desktop changes, workspace format changes.

**Approaches**
1. Platform `RemoteViews` with a device-private copy of the shown text (chosen): no dependency, and it draws without opening the synced folder.
2. Jetpack Glance: Compose-style code, but a new dependency for two text fields.
3. Read the folder from the widget: fresher text, but slow folder access in the background.

**Constraints:** the widget choice and copied text stay in app preferences on the phone; removing the widget deletes them.
