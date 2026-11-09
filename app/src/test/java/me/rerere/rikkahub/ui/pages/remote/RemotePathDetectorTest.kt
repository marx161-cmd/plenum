package me.rerere.rikkahub.ui.pages.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemotePathDetectorTest {
    @Test
    fun findsAbsolutePathUnderTap() =
        assertEquals("/home/comrade/tmp/render_0012.png", findRemotePathAt("Saved to /home/comrade/tmp/render_0012.png, open it", 25))

    @Test
    fun findsTildePathAndTrimsPunctuation() = assertEquals("~/shots/a.png", findRemotePathAt("see ~/shots/a.png.", 8))

    @Test
    fun ignoresTapOutsideAnyPath() = assertNull(findRemotePathAt("Saved to /tmp/x.png now", 2))

    @Test
    fun doesNotMatchUrlPaths() = assertNull(findRemotePathAt("https://example.com/home/x", 20))

    @Test
    fun stopsAtShellMetacharacters() = assertEquals("/tmp/x", findRemotePathAt("/tmp/x&rm -rf ~/foo", 3))

    @Test
    fun stripsClaudeCodeLineGutterPrefix() =
        assertEquals("/home/comrade/shots/out.md", findRemotePathAt("  ⎿  Wrote /home/comrade/shots/out.md (12 lines)", 20))
}
