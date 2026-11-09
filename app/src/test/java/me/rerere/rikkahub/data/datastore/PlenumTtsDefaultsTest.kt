package me.rerere.rikkahub.data.datastore

import me.rerere.tts.provider.TTSProviderSetting
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.uuid.Uuid

/** Plenum flavor only (BuildConfig.IS_PLENUM): comrade's Kokoro is seeded and selected unless the user picked something else. */
class PlenumTtsDefaultsTest {
    @Test
    fun plenumSeedsKokoroProviderAndSelectsIt() {
        val s = Settings().withBuiltInDefaults()
        val kokoro = s.ttsProviders.single { it.id == PLENUM_KOKORO_TTS_ID } as TTSProviderSetting.OpenAI
        assertEquals("http://100.108.8.60:8774/v1", kokoro.baseUrl)
        assertEquals("af_heart", kokoro.voice)
        assertEquals(PLENUM_KOKORO_TTS_ID, s.selectedTTSProviderId)
    }

    @Test
    fun userChoiceOfAnotherProviderIsKept() {
        val other = Uuid.random()
        val s = Settings(selectedTTSProviderId = other).withBuiltInDefaults()
        assertEquals(other, s.selectedTTSProviderId)
    }

    @Test
    fun seedIsIdempotent() {
        val s = Settings().withBuiltInDefaults().withBuiltInDefaults()
        assertEquals(1, s.ttsProviders.count { it.id == PLENUM_KOKORO_TTS_ID })
    }

    /** Review finding 2026-11-09: the seed must switch the selection ONCE, not on every normalization. */
    @Test
    fun systemTtsStaysSelectedOncePlenumIsSeeded() {
        val seeded = Settings().withBuiltInDefaults()
        val s = seeded.copy(selectedTTSProviderId = DEFAULT_SYSTEM_TTS_ID).withBuiltInDefaults()
        assertEquals(DEFAULT_SYSTEM_TTS_ID, s.selectedTTSProviderId)
    }
}
