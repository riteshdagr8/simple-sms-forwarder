package com.example.smsmail.forward

import com.sun.mail.smtp.SMTPAddressFailedException
import com.sun.mail.smtp.SMTPSendFailedException
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Date
import java.util.Properties
import javax.activation.DataHandler
import javax.activation.DataSource
import javax.mail.AuthenticationFailedException
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.SendFailedException
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.util.ByteArrayDataSource

data class MailConfig(val gmailAddress: String, val appPassword: String, val destination: String)

data class MailAttachment(val name: String, val mimeType: String, val bytes: ByteArray)

/** Failure while sending. [permanent] = retrying will not help (bad credentials, rejected address, too large). */
class MailSendException(message: String, val permanent: Boolean, cause: Throwable? = null) :
    Exception(message, cause)

/** Sends mail through Gmail SMTP (smtp.gmail.com:465, SSL) using a Gmail App Password. */
object Mailer {
    private const val HOST = "smtp.gmail.com"
    private const val PORT = 465

    fun send(
        config: MailConfig,
        subject: String,
        body: String,
        attachments: List<MailAttachment> = emptyList(),
        sentDate: Date? = null
    ) {
        try {
            val props = Properties().apply {
                put("mail.smtp.host", HOST)
                put("mail.smtp.port", PORT.toString())
                put("mail.smtp.ssl.enable", "true")
                put("mail.smtp.ssl.checkserveridentity", "true")
                put("mail.smtp.auth", "true")
                put("mail.smtp.connectiontimeout", "20000")
                put("mail.smtp.timeout", "30000")
                put("mail.smtp.writetimeout", "30000")
            }
            val session = Session.getInstance(props)
            val message = MimeMessage(session).apply {
                setFrom(InternetAddress(config.gmailAddress, false))
                setRecipients(Message.RecipientType.TO, InternetAddress.parse(config.destination, true))
                setSubject(subject, "UTF-8")
                if (sentDate != null) setSentDate(sentDate)
                if (attachments.isEmpty()) {
                    setText(body, "UTF-8")
                } else {
                    val textPart = MimeBodyPart().apply {
                        setText(body, "UTF-8")
                    }
                    val multipart = MimeMultipart("mixed").apply { addBodyPart(textPart) }
                    attachments.forEachIndexed { index, att ->
                        val part = MimeBodyPart().apply {
                            dataHandler = DataHandler(InMemoryDataSource(att.bytes, att.mimeType, att.name))
                            fileName = att.name
                            // Unique content id so Gmail does not fold identical parts together
                            setContentID("<att${index}_${System.nanoTime()}@simple-sms-forwarder>")
                        }
                        multipart.addBodyPart(part)
                    }
                    setContent(multipart)
                }
                saveChanges()
            }
            Transport.send(message, config.gmailAddress, config.appPassword)
        } catch (e: MessagingException) {
            val (permanent, text) = classify(e)
            throw MailSendException(text, permanent, e)
        } catch (e: Exception) {
            // Socket timeouts, DNS failures, TLS hiccups: worth retrying later
            throw MailSendException(e.message ?: e.javaClass.simpleName, permanent = false, cause = e)
        }
    }

    private fun classify(e: MessagingException): Pair<Boolean, String> {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 10) {
            when (t) {
                is AuthenticationFailedException ->
                    return true to "Gmail sign-in failed. Check the Gmail address and App Password."
                is SMTPAddressFailedException ->
                    return (t.returnCode in 500..599) to "SMTP ${t.returnCode}: ${t.message}"
                is SMTPSendFailedException ->
                    return (t.returnCode in 500..599) to "SMTP ${t.returnCode}: ${t.message}"
                is SendFailedException -> {
                    val rejected = !t.invalidAddresses.isNullOrEmpty() || !t.validUnsentAddresses.isNullOrEmpty()
                    return rejected to (t.message ?: "Send failed")
                }
            }
            t = t.cause ?: (t as? MessagingException)?.nextException
            depth++
        }
        return false to (e.message ?: e.javaClass.simpleName)
    }

    /** Minimal in-memory DataSource for attachments (Android has no FileDataSource). */
    private class InMemoryDataSource(
        private val bytes: ByteArray,
        private val mime: String,
        private val fileName: String
    ) : DataSource {
        override fun getContentType(): String = mime.ifBlank { "application/octet-stream" }
        override fun getName(): String = fileName
        override fun getInputStream(): InputStream = ByteArrayInputStream(bytes)
        override fun getOutputStream(): OutputStream = throw UnsupportedOperationException("read-only")
    }
}
