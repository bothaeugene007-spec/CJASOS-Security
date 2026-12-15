# iOS client

The iOS source is being built as a native Swift client. Background microphone/camera access is constrained by iOS policy; do not promise covert, unrestricted or guaranteed background recording. Guard Mode must be explicitly armed, permissions explained, and capture indicators respected.

Planned components:
- SwiftUI home, Guard Mode and SOS screens.
- AVAudioEngine input tap feeding a short in-memory PCM ring buffer while armed.
- On SOS, write the pre-trigger buffer to a local WAV/CAF file and start supported foreground audio/video capture.
- URLSession authenticated request runner with single-flight refresh and exactly one retry after HTTP 401.
- Keychain token storage and encrypted evidence staging.
- APNs registration and location sharing only after explicit consent.

No iOS app bundle or signed build is available yet. An Apple Developer Team, bundle identifier, signing profile and physical-device verification are required before distribution.


The platform-independent ring-buffer core is exposed as a Swift Package in this folder and has XCTest coverage in `Tests/CJASOSCoreTests`.
