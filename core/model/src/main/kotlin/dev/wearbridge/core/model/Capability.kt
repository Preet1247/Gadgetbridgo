package dev.wearbridge.core.model

/**
 * A capability a device driver *may* offer. Drivers report the set they actually support for a given
 * model (and, where the protocol allows, after querying the device at runtime). UI must hide or
 * disable functionality whose capability is absent: never assume every device supports every feature.
 */
enum class Capability {
    DEVICE_INFO,
    BATTERY,
    TIME_SYNC,
    NOTIFICATIONS,
    NOTIFICATION_DISMISS,
    CALL_NOTIFICATIONS,
    ALARMS,
    ACTIVITY_SYNC,
    STEPS,
    HEART_RATE,
    HEART_RATE_REALTIME,
    SLEEP,

    /** SpO2 readings arrive with the activity sync. */
    SPO2,

    /** Stress readings arrive with the activity sync. */
    STRESS,
    WORKOUTS,
    WEATHER,
    MUSIC_CONTROL,
    FIND_DEVICE,
    FIND_PHONE,
    DEVICE_SETTINGS,
}

/**
 * How confident we are that an implementation works. Shown to the user; never upgraded without
 * evidence (see DEVICE_COMPATIBILITY.md).
 */
enum class SupportLevel {
    /** Verified on physical hardware, with documented firmware/Android versions. */
    HARDWARE_VERIFIED,

    /** Implemented from source-level protocol analysis and tested only against the simulator. */
    SIMULATOR_TESTED,

    /**
     * Not in the reference source: discovery name and protocol are *inferred* from sibling models.
     * Connecting is allowed as an explicit experiment; nothing is claimed to work.
     */
    INFERRED,

    /** Detected and listed, but no working protocol driver yet. */
    DETECTION_ONLY,

    /** Simulated device, for demos and tests. Never talks to real hardware. */
    SIMULATED,
}
