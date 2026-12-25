/**
 * This app used to be called Holy Eye. Android ties the granted permissions to these exact class names, so
 * they and the application id have to stay as they were: otherwise an update would switch off the
 * accessibility service and the device admin of everyone who already uses the app.
 * The third old name, MainActivity, is an alias in the manifest.
 */
package com.example.phase1

class WindowStateTrackerService : com.persistencelens.app.WindowStateTrackerService()

class GuardAdminReceiver : com.persistencelens.app.GuardAdminReceiver()
