# SDKPerf GUI

A web interface for [SDKPerf](https://docs.solace.com/SDKPerf/SDKPerf.htm), Solace's messaging test tool. Add any number of publishers and subscribers, start and stop them separately, and watch message rates, latency and final results. Ready-made scenarios show load balancing, failover, guaranteed delivery and more. Graphs show rates, latency, queue depths and how a queue's messages are shared out. Every client shows the SDKPerf command it runs, with each option explained, so you can learn SDKPerf or carry on from a terminal.

It runs entirely on your own computer: the page is served only to browsers on the same machine.

![Load Balancing while it runs](server/src/main/resources/web/guide-overview.webp)

The full guide is in the app: choose Help.

## Install

**Mac:** open the `.dmg` and drag SDKPerf GUI into Applications. Java is included. The app is not signed by a registered Apple developer, so if macOS blocks it the first time, open System Settings > Privacy & Security and choose Open Anyway.

**Windows, Linux and other Macs:** install Java 17 or later, unzip the `.zip`, and run `bin/sdkperfgui` (`bin\sdkperfgui.bat` on Windows).

Your browser opens by itself. To finish, choose Quit on the page.

The original Swing version, 1.3, is on the [`swing-1.3` branch](https://github.com/dwray/SDKPerfGUI/tree/swing-1.3). There is also a [very serious product announcement](docs/announcement.md).

## Build

You need a JDK, version 17 or later. SDKPerf is not in a public repository, so first download the JCSMP, MQTT and REST zips, version 10.30.2, from the [SDKPerf page](https://docs.solace.com/SDKPerf/SDKPerf.htm) into `vendor/`.

For Solace's headline font, also put `NewSpirit-Medium.woff2` in `vendor/`. It is licensed to Solace, so do not publish packages that contain it. Without it, headlines use Figtree.

| Command | Result |
|---|---|
| `./gradlew :server:run` | Runs from source |
| `./gradlew :server:dmg` | Mac app, for the kind of Mac you build on |
| `./gradlew :server:distZip` | Zip for any system with Java |
| `./gradlew test` | Tests that need no broker |
| `./gradlew test -Dbroker.host=localhost:55554` | All tests, including those against a broker (set `-Dbroker.mqtt` and `-Dbroker.rest` if its ports are not the usual ones, and `-Dbroker.admin=http://localhost:8080` to test queue depths with the login admin/admin) |

The packages are written to `server/build/distributions`.
