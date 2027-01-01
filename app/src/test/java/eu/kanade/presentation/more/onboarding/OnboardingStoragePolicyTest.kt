package eu.kanade.presentation.more.onboarding

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.File

class OnboardingStoragePolicyTest {

    @Test
    fun `android 11 plus offers all files access only when manifest declares it`() {
        OnboardingStoragePolicy.canOfferDefaultAllFilesAccess(sdkInt = 30, declaresManageExternalStorage = true) shouldBe true
        OnboardingStoragePolicy.canOfferDefaultAllFilesAccess(sdkInt = 35, declaresManageExternalStorage = true) shouldBe true
        OnboardingStoragePolicy.canOfferDefaultAllFilesAccess(sdkInt = 35, declaresManageExternalStorage = false) shouldBe false
    }

    @Test
    fun `android 8 to 10 always offers its runtime storage permission path`() {
        for (sdk in 26..29) {
            OnboardingStoragePolicy.canOfferDefaultAllFilesAccess(sdk, declaresManageExternalStorage = false) shouldBe true
        }
    }

    @Test
    fun `storage step resets busy and callback on every denial path`() {
        val candidates = listOf(
            File("app/src/main/java/eu/kanade/presentation/more/onboarding/StorageStep.kt"),
            File("src/main/java/eu/kanade/presentation/more/onboarding/StorageStep.kt"),
        )
        val source = candidates.first { it.isFile }.readText()
        source.contains("denyAndFinish()") shouldBe true
        // Denial helper finishes accept (sets busy=false and invokes callback(false)).
        val helperStart = source.indexOf("private fun denyAndFinish(")
        val helperEnd = source.indexOf("private fun finishAccept", helperStart)
        val helper = source.substring(helperStart, helperEnd)
        helper.contains("finishAccept(false)") shouldBe true

        // Launcher callbacks do not early-return when pendingPermissionAction was lost on recreation.
        source.contains("pendingPermissionAction") shouldBe false
        // Write permission denial calls denyAndFinish.
        source.contains("if (granted) continueDefaultCreation() else denyAndFinish()") shouldBe true
    }
}
