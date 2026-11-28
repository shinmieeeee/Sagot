# 📱 Sagot: An Offline Classroom Quiz App Using a Hosted Local Wi-Fi Network

> A native Android application built with Kotlin and Jetpack Compose that turns a host's phone into a local quiz server—allowing classes to run live, scored quizzes with zero internet access.

---

## 📖 Overview
Live quiz platforms require stable internet access, which often fails or slows down when an entire class connects simultaneously. **Sagot** solves this by running an embedded Ktor WebSocket server directly on the host's phone over a mobile hotspot or local Wi-Fi network. Students join instantly by scanning a QR code, answer timed questions, and retain their scores even if their connection drops.

## ✨ Key Features
* **Dual-Mode Architecture:** Single Android app supporting both **Host (Teacher)** and **Client (Student)** modes.
* **Zero-Internet Local Server:** Embedded Ktor (CIO) + WebSockets server running inside an Android Foreground Service.
* **Instant QR Join:** Host generates a QR code encoding its runtime local IP, port, and session ID; students scan via CameraX + ML Kit.
* **Real-Time Quiz & Leaderboard:** Timed multiple-choice questions with live score updates ranked by accuracy and response speed.
* **Resilient Session Rejoin:** Token-based reconnection restores a student's score and rank within seconds after a disconnect or IP change.
* **Offline Persistence & Export:** Stores quizzes and results locally via Room (SQLite) and exports final scores to **CSV**.

## 🛠️ Tech Stack
* **Language & UI:** Kotlin, Jetpack Compose, Kotlin Coroutines
* **Embedded Server & Networking:** Ktor (CIO engine), WebSockets, `kotlinx.serialization` (JSON)
* **QR Generation & Scanning:** ZXing, CameraX, ML Kit
* **Local Storage:** Room (SQLite), CSV Export
* **Background Execution:** Android Foreground Service

## 👥 Team Composition (Group 3 — CS 3102)
* **Bugtong, Aleckxa Reign D.** – UI/UX Designer & Frontend Developer
* **Ramos, Shin-mie** – Logic & Database Developer
* **Rioflorido, Juliana Cecille P.** – Backend & Network Developer

---
*CS 312: Mobile Computing — Batangas State University (The National Engineering University)*
```[cite: 3, 4, 8, 9]

---
