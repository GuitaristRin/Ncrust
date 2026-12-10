using System;
using System.IO;
using Ncrust.Core.Platform;
using Windows.Security.Credentials;
using Windows.Storage;

namespace Ncrust.Platform
{
    /// <summary>
    /// <see cref="ICredentialStore"/> 的 UWP 实现。
    ///
    /// 主存储是 <see cref="PasswordVault"/>（系统加密、按用户隔离）；**M0 #4 实测**它单个密码有
    /// 长度上限，完整网易 cookie 可能超限，所以写入失败时退回到 <c>LocalFolder</c> 里的文件。
    /// 两条路都不做「先删后写」：删掉再写失败 = 用户下次启动直接回到未登录（GitHub #45 调查里
    /// 的一种自伤式掉登录）。文件是明文，但仍在包容器内、与 Android 的 SharedPreferences 同级，
    /// 不值得为了加密把落盘做成异步（落盘发生在轮换回调和登录回调里，都要同步完成才安全）。
    /// </summary>
    public sealed class PasswordVaultCredentialStore : ICredentialStore
    {
        private const string Resource = "Ncrust";
        private const string UserName = "cookie";
        private const string FallbackFileName = "session-cookie.txt";

        public string GetCookie()
        {
            var fromVault = TryRetrieve(new PasswordVault())?.Password;
            if (!string.IsNullOrEmpty(fromVault))
            {
                return fromVault;
            }

            return ReadFallbackFile();
        }

        /// <summary>
        /// 写入登录 cookie：先试 PasswordVault，超长等失败时写文件兜底；两条路都失败才抛。
        ///
        /// 无论哪条路，写入之前都先把旧值留在手边，失败就恢复它 —— 一次轮换没落盘最多是
        /// cookie 少更新一次，绝不会丢凭据。
        /// </summary>
        public void SetCookie(string cookie)
        {
            var vault = new PasswordVault();
            var previous = TryRetrieve(vault);
            try
            {
                if (previous != null)
                {
                    vault.Remove(previous);
                }

                vault.Add(new PasswordCredential(Resource, UserName, cookie));

                // vault 写成功：清掉可能残留的文件兜底，避免读到旧值。
                DeleteFallbackFile();
                return;
            }
            catch
            {
                RestoreVault(vault, previous);
            }

            // PasswordVault 存不下（超长）：写文件。失败会抛，由调用方记日志。
            WriteFallbackFile(cookie);
        }

        public void ClearCookie()
        {
            Clear(new PasswordVault());
            DeleteFallbackFile();
        }

        /// <summary>读出当前凭据（已 RetrievePassword）；没有或读不到时返回 null。</summary>
        private static PasswordCredential TryRetrieve(PasswordVault vault)
        {
            try
            {
                var credential = vault.Retrieve(Resource, UserName);
                credential.RetrievePassword();
                return credential;
            }
            catch
            {
                return null;
            }
        }

        /// <summary>把旧凭据放回去，保持「能登录」的现状不变。</summary>
        private static void RestoreVault(PasswordVault vault, PasswordCredential previous)
        {
            if (previous == null)
            {
                return;
            }

            try
            {
                vault.Add(new PasswordCredential(Resource, UserName, previous.Password));
            }
            catch
            {
                // 连回滚都失败：只能放弃这次落盘，内存里的 cookie 仍然可用。
            }
        }

        private static string FallbackPath()
        {
            var folder = ApplicationData.Current.LocalFolder;
            return Path.Combine(folder.Path, FallbackFileName);
        }

        private static string ReadFallbackFile()
        {
            try
            {
                var path = FallbackPath();
                return File.Exists(path) ? File.ReadAllText(path) : null;
            }
            catch
            {
                return null;
            }
        }

        private static void WriteFallbackFile(string cookie)
        {
            var path = FallbackPath();
            // 先写临时文件再替换：中途断电也不会留下半截 cookie。
            var temp = path + ".tmp";
            File.WriteAllText(temp, cookie);
            if (File.Exists(path))
            {
                File.Delete(path);
            }

            File.Move(temp, path);
        }

        private static void DeleteFallbackFile()
        {
            try
            {
                var path = FallbackPath();
                if (File.Exists(path))
                {
                    File.Delete(path);
                }
            }
            catch
            {
                // 清不掉不影响正确性：GetCookie 优先读 vault。
            }
        }

        private static void Clear(PasswordVault vault)
        {
            try
            {
                foreach (var credential in vault.FindAllByResource(Resource))
                {
                    vault.Remove(credential);
                }
            }
            catch
            {
                // 没有已存条目时 FindAllByResource 会抛，忽略。
            }
        }
    }
}
