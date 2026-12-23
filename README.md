# T114 Alerta

Android app prototype that receives earthquake alerts and lets people report if they are safe, even when the phone is locked. The app is in Spanish.

The phone acts as a simulated T114 device. It listens to a central program on a PC through Bluetooth, or Wi-Fi as a backup.

```mermaid
flowchart LR
  A[Central program on the PC] -- alert: magnitude, distance, time --> B[Android app]
  B -- siren, vibration, full screen --> C[Person]
  C -- I am fine / I need help --> B
  B -- answer + location --> A
```

## What it does

- Keeps listening with the screen off, using a foreground service
- Plays a siren on the alarm channel and vibrates
- Shows the alert over the lock screen, with buttons to answer "Estoy bien" or "Necesito ayuda"
- Sends the answer with the last known location, without Google Play Services
- Has a local test button to try the alarm without the PC

## Tech

- Kotlin and the Android platform, with no external libraries (Android 8 or newer)
- Bluetooth Low Energy (GATT) and HTTP
- GitHub Actions builds the APK on every change and publishes it in [Releases](https://github.com/gustavogerenaromero/T114-sismos/releases)

## Status and limits

- It is a prototype for learning and drills. **Do not use it as a real safety system.**
- The central program for the PC (`cerebro.py`) is not in this repository, so here you can only try the app with the local test button.
- Some phones close background apps to save battery, and "Do not disturb" can block the alarm.

Installation and use, in Spanish: [LEEME.md](LEEME.md)
