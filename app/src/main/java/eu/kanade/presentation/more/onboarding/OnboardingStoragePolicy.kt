package eu.kanade.presentation.more.onboarding

/** F03: pure decision rules for the onboarding default-folder permission flow. */
internal object OnboardingStoragePolicy {

    /**
     * On Android 11+ the All Files Access settings page can only grant the permission when the
     * package declares MANAGE_EXTERNAL_STORAGE. FOSS removes it from the manifest, so offering
     * the page there is a dead end; SAF is the supported path on every Android version.
     */
    fun canOfferDefaultAllFilesAccess(
        sdkInt: Int,
        declaresManageExternalStorage: Boolean,
    ): Boolean = sdkInt < 30 || declaresManageExternalStorage
}
