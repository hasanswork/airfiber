# Changelog

## 1.0 (2026-12-19)

First version: TV receiver, phone sender, Windows sender with installer.

Checked on an Android TV 14 emulator (arm64), sending from the Mac build of the Windows sending
code and from the phone app installed on the same emulator:

- pairing: the "Allow?" question on the TV, remembered afterwards; refusal when the TV app is not
  on screen; an unknown pass is refused for uploads
- 6 B to 1.5 GB files arrive with matching checksums; folders and names with spaces and
  non-English letters keep their structure; `../` in a name cannot leave the folder
- a transfer cut at 84 of 200 MB continued from 84 MB and the checksum matched
- 42 files sent three at a time; three large files in parallel
- the receiver keeps working with another app on screen and starts by itself after a reboot
- the TV screen with the remote: focus moves between the buttons and the file list, OK opens the
  Open/Delete menu
- discovery by broadcast (phone app → TV app)

Not checked on real hardware yet: the Windows window and installer (built, never run on
Windows), real Wi-Fi speed, opening/installing files on a real TV box, the system file picker on
a phone.
