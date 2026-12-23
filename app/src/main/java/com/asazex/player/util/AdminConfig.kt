package com.asazex.player.util

/**
 * Firebase project configuration for Admin Sync.
 *
 * Baked in since v2.5: the owner's free Firebase project `ns-player-admin`
 * (created 2026-12-23) so no per-phone setup typing is needed. The Firebase
 * Web API key and project id are not secrets by themselves — access is
 * controlled by Firebase Auth + Firestore security rules
 * (docs/firestore.rules): a phone may write only its own devices/{uid} doc,
 * and only the admin account may list/read all devices.
 *
 * The owner can still override these in the app:
 * Settings -> Admin Panel -> Firebase setup.
 */
object AdminConfig {
    const val FIREBASE_API_KEY = "AIzaSyANFvRc7KqoXKQlwj3M-Luz2jr6I0VMOzc"
    const val FIREBASE_PROJECT_ID = "ns-player-admin"
}
