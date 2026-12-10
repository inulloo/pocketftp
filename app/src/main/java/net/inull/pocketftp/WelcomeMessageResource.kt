package net.inull.pocketftp

import org.apache.ftpserver.ftplet.FtpReply
import org.apache.ftpserver.message.MessageResource

/**
 * 220 欢迎语的消息资源包装器。
 *
 * Apache FtpServer 在连接建立时以 `code=220, subId=null` 读取欢迎语，
 * 这里在委托给默认资源之前拦截，替换成界面里填写的自定义欢迎语。
 *
 * @param delegate 默认消息资源（用于其余 FTP 回复文案）
 * @param welcome 用户填写的欢迎语；空白时不替换，沿用默认文案
 */
internal class WelcomeMessageResource(
    private val delegate: MessageResource,
    private val welcome: String,
) : MessageResource {

    /** 可选语言列表，直接透传默认实现。 */
    override fun getAvailableLanguages(): List<String> = delegate.getAvailableLanguages()

    /**
     * 取某条 FTP 回复文案。
     *
     * 仅当“220 服务就绪 + subId 为空 + 欢迎语非空白”时替换，其余情况原样委托。
     */
    override fun getMessage(code: Int, subId: String?, language: String?): String? {
        if (code == FtpReply.REPLY_220_SERVICE_READY && subId == null && welcome.isNotBlank()) {
            return welcome
        }
        return delegate.getMessage(code, subId, language)
    }

    /** 某语言下的全部消息文案，直接透传默认实现。 */
    override fun getMessages(language: String?): Map<String, String> = delegate.getMessages(language)
}

