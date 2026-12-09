package com.takahashirinta.ncrust.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话失效的连续确认计数（issue #45）：单次 301 不清 cookie，只有 `account/get`
 * 连续 N 次明确失效才允许清。这里锁住计数语义，避免退回「一次失败就登出」。
 */
class ExpiryConfirmationTest {

    @Test
    fun `single invalid is not enough`() {
        val policy = ExpiryConfirmation(required = 2)
        assertFalse(policy.onAccountGetInvalid())
        assertEquals(1, policy.consecutiveFailures())
    }

    @Test
    fun `two consecutive invalid confirm expiry`() {
        val policy = ExpiryConfirmation(required = 2)
        assertFalse(policy.onAccountGetInvalid())
        assertTrue(policy.onAccountGetInvalid())
        // 达到阈值后保持 true（后续复核对已清 cookie 的路径不会再走到清盘，但语义上仍是「已确认」）。
        assertTrue(policy.onAccountGetInvalid())
    }

    @Test
    fun `valid in between resets the counter`() {
        val policy = ExpiryConfirmation(required = 2)
        assertFalse(policy.onAccountGetInvalid())
        policy.onAccountGetValid()
        assertEquals(0, policy.consecutiveFailures())
        assertFalse("恢复后重新计数：一次失效不能直接确认", policy.onAccountGetInvalid())
    }

    @Test
    fun `inconclusive result neither counts nor resets`() {
        val policy = ExpiryConfirmation(required = 2)
        policy.onAccountGetInvalid()
        policy.onInconclusive()
        assertEquals(1, policy.consecutiveFailures())
        assertTrue(policy.onAccountGetInvalid())
    }

    @Test
    fun `reset clears failures`() {
        val policy = ExpiryConfirmation(required = 2)
        policy.onAccountGetInvalid()
        policy.reset()
        assertEquals(0, policy.consecutiveFailures())
        assertFalse(policy.onAccountGetInvalid())
    }

    @Test
    fun `required is configurable`() {
        val policy = ExpiryConfirmation(required = 3)
        assertFalse(policy.onAccountGetInvalid())
        assertFalse(policy.onAccountGetInvalid())
        assertTrue(policy.onAccountGetInvalid())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `required must be positive`() {
        ExpiryConfirmation(required = 0)
    }
}
