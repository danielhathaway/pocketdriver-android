# PocketDriver Google Play submission draft

PocketDriver is a user-started Wi-Fi and Bluetooth network survey and route recorder. Publish the bundled [PocketDriver Privacy Policy](../app/src/main/assets/privacy-policy.html) as a public HTTPS page and enter that URL in Play Console. The same policy is available in the app. The listed developer is Daniel Hathaway and the privacy contact is codechem@proton.me.

## Store listing text

**Short description**

Record and map nearby Wi-Fi and Bluetooth signals along your route.

**Feature and permissions paragraph**

Start a survey to record precise location and nearby Wi-Fi and Bluetooth observations along your route. Recording can continue when the screen is off or another app is open. Stop from PocketDriver or its recording notification. Review saved recordings on your device and export an unencrypted CSV to a destination you choose. Online OpenStreetMap tiles are optional.

## Data safety answers

| Play Console prompt | Draft answer |
| --- | --- |
| Does your app collect or share any of the required user data types? | **Yes.** Optional online tiles send the viewed area and IP address to the OpenStreetMap Foundation. |
| Precise location | **Collected · Optional · App functionality · Ephemeral processing: No.** High-zoom tiles are requested for the saved route or observation area when the user confirms online tiles. |
| Approximate location | **Collected · Optional · App functionality · Ephemeral processing: No.** Coarser route tiles can reveal an approximate area. OpenStreetMap also describes geographic routing of tile requests using IP addresses. |
| Device or other IDs | **Include if the release audit confirms identifier use.** The tile endpoint receives the connection IP address and a User-Agent identifying PocketDriver. The User-Agent is common to all installations. Play's classification of IP addresses depends on how they are used. |
| Is the map data shared? | **No under the user-initiated disclosure and consent exception.** The user sees which information goes to OpenStreetMap and confirms before online requests are enabled. The privacy policy still names the recipient. |
| Is all collected data encrypted in transit? | **Yes for PocketDriver's direct tile requests**, which use HTTPS. Confirm against release traffic and dependency disclosures before answering Yes in Console. |
| Can users request data deletion? | **Use app settings for local data deletion.** The in-app reset removes local recordings and cached maps. For a Console question about deletion of collected data, answer **No** unless a verified process covers the OpenStreetMap data included in the declaration. Users manage their own exported copies. |
| Can users create an account? | **No.** PocketDriver has no accounts. |

The on-device GPS and radio database is outside Play's collection definition while it stays on the device. CSV export is a separate user-initiated action. PocketDriver writes a file to the user's chosen Android document provider and makes no export upload of its own. The sharing exception applies when the user reasonably expects the chosen recipient to receive it. Verify a cloud destination before treating exports as outside collection scope. If the release sends CSV data off device as part of an export, include the applicable export fields as optional collection and review the transit answer for that path. Verify all distributed variants and any SDK disclosures before submitting these answers. [Google Play Data safety guidance](https://support.google.com/googleplay/android-developer/answer/10787469) · [OpenStreetMap Foundation Privacy Policy](https://osmfoundation.org/wiki/Privacy_Policy)

## Permissions declarations

**Foreground service type**

`location`. PocketDriver starts a foreground service immediately after the user chooses to record. Location fixes are needed as the user moves so Wi-Fi and Bluetooth measurements can be matched to the route, including while the screen is off or another app is open. Deferring the work would lose location fixes and signal observations from that part of the route. The ongoing notification identifies the recording and offers Stop. Capture ends when the recording is stopped. [Foreground service policy](https://support.google.com/googleplay/android-developer/answer/16559646)

**Precise location use case**

Choose **Network diagnostics** when offered. PocketDriver needs recurring precise fixes to associate nearby signal observations with individual points along a route. Coarse fixes cannot reliably distinguish nearby survey points, and a single location fix cannot describe a moving survey. Android also requires `ACCESS_FINE_LOCATION` for `WifiManager.startScan()` and `getScanResults()` at PocketDriver's target API level. The declaration becomes mandatory January 27, 2027. [Minimum-scope location declaration](https://support.google.com/googleplay/android-developer/answer/17033915) · [Android Wi-Fi scanning](https://developer.android.com/develop/connectivity/wifi/wifi-scan)

**Review video**

On a physical Android device, show Start, the disclosure and permission prompts, a recording with usable location updates, the ongoing notification after switching apps, and Stop from that notification. Reopen PocketDriver and show that the session ended. Include the link in the foreground service declaration.

## Release upload

1. Create the Play app with the release application ID `com.codechem.pocketdriver`. Confirm the ID is available before the first upload. The store version installs separately from the old debug build, with its own recording database. Sign the release AAB with the Play upload key and upload it to an internal test track. Verify 16 KB alignment in the uploaded bundle and generated APKs. [Application ID](https://developer.android.com/build/configure-app-module) · [Play App Signing](https://support.google.com/googleplay/android-developer/answer/9842756) · [16 KB verification](https://developer.android.com/guide/practices/page-sizes)
2. Test the real recording and Stop flows, notification denial, offline maps, the opt-in HTTPS tile path, and local and cloud CSV destinations. Confirm the release manifest and Data safety answers against those results.
3. Submit the privacy policy URL, Data safety form, foreground service declaration, and the remaining App content forms. For an eligible new personal developer account, complete Play's closed test with at least 12 continuously opted-in testers for 14 days before applying for production access. [Personal account testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
