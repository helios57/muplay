package io.github.helios57.nitrosonic.network

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ServerTimeTest {

  @Test
  fun `a time is the same moment however the server writes it`() {
    // Navidrome, a server that sends an offset, and one that sends no zone.
    assertThat(ServerTime.epochMs("2026-12-22T01:26:49.847339873Z")).isEqualTo(1_797_902_809_847L)
    assertThat(ServerTime.epochMs("2026-12-22T02:26:49.847+01:00")).isEqualTo(1_797_902_809_847L)
    assertThat(ServerTime.epochMs("2026-12-22T01:26:49.847")).isEqualTo(1_797_902_809_847L)
  }

  @Test
  fun `what is not a time is no time`() {
    assertThat(ServerTime.epochMs("")).isNull()
    assertThat(ServerTime.epochMs("yesterday")).isNull()
    assertThat(ServerTime.epochMs("2026-12-22")).isNull()
  }
}
