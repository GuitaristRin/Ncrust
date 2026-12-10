using Ncrust.Core.Account;
using Xunit;

namespace Ncrust.Core.Tests;

/// <summary>
/// 「会话确已失效」的连续确认计数（与 Android <c>ExpiryConfirmationTest</c> 同口径）。
/// 背景（#45）：单次 301 / 单次「account 为空」不足以清掉持久化 cookie。
/// </summary>
public class ExpiryConfirmationTests
{
    [Fact]
    public void RequiresConsecutiveFailures()
    {
        var confirmation = new ExpiryConfirmation(required: 2);

        Assert.False(confirmation.OnAccountGetInvalid());
        Assert.Equal(1, confirmation.ConsecutiveFailures);

        Assert.True(confirmation.OnAccountGetInvalid());
        Assert.Equal(2, confirmation.ConsecutiveFailures);

        // 达到阈值后继续失效仍然是「已确认」，不会溢出。
        Assert.True(confirmation.OnAccountGetInvalid());
    }

    [Fact]
    public void ValidResetsTheCounter()
    {
        var confirmation = new ExpiryConfirmation(required: 2);

        confirmation.OnAccountGetInvalid();
        confirmation.OnAccountGetValid();

        Assert.Equal(0, confirmation.ConsecutiveFailures);
        Assert.False(confirmation.OnAccountGetInvalid());
    }

    [Fact]
    public void ResetForgetsPreviousEvidence()
    {
        var confirmation = new ExpiryConfirmation(required: 2);
        confirmation.OnAccountGetInvalid();

        confirmation.Reset();

        Assert.Equal(0, confirmation.ConsecutiveFailures);
        Assert.False(confirmation.OnAccountGetInvalid());
    }

    [Fact]
    public void RequiredOneConfirmsImmediately()
    {
        var confirmation = new ExpiryConfirmation(required: 1);

        Assert.True(confirmation.OnAccountGetInvalid());
    }

    [Fact]
    public void InvalidRequiredIsRejected()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => new ExpiryConfirmation(required: 0));
    }
}
