package org.jetbrains.bazel.android

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PreviewBuildQueueTest {
  @Test
  fun `typing pauses the timer and a busy build gets only one follow-up`() = runTest {
    val first = CompletableDeferred<Unit>()
    var builds = 0
    val queue = PreviewBuildQueue(backgroundScope) {
      builds++
      first.await()
    }
    queue.request()
    advanceTimeBy(800)
    queue.request()
    advanceTimeBy(800)
    builds shouldBe 0
    advanceTimeBy(300)
    builds shouldBe 1
    repeat(5) { queue.request() }
    advanceTimeBy(2000)
    builds shouldBe 1
    first.complete(Unit)
    advanceTimeBy(3000)
    builds shouldBe 2
  }

  @Test
  fun `cancelling a build leaves the next edit eligible`() = runTest {
    var builds = 0
    val queue = PreviewBuildQueue(backgroundScope) {
      if (++builds == 1) throw CancellationException("cancelled by user")
    }
    queue.request()
    advanceTimeBy(1100)
    queue.request()
    advanceTimeBy(1100)
    builds shouldBe 2
  }
}
