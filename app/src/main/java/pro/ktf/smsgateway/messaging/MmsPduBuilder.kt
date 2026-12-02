package pro.ktf.smsgateway.messaging

import android.content.Context
import pro.ktf.smsgateway.messaging.pdu.CharacterSets
import pro.ktf.smsgateway.messaging.pdu.EncodedStringValue
import pro.ktf.smsgateway.messaging.pdu.PduBody
import pro.ktf.smsgateway.messaging.pdu.PduComposer
import pro.ktf.smsgateway.messaging.pdu.PduHeaders
import pro.ktf.smsgateway.messaging.pdu.PduPart
import pro.ktf.smsgateway.messaging.pdu.SendReq

/** Builds an M-Send.req PDU: SMIL + 1 image + optional text, as used by the gateway (§2.2). */
object MmsPduBuilder {

    class Image(val bytes: ByteArray, val contentType: String)

    fun build(context: Context, to: String, subject: String?, text: String?, image: Image): ByteArray {
        val imageName = "image." + when (image.contentType) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            else -> "jpg"
        }
        val hasText = !text.isNullOrEmpty()

        val body = PduBody()
        body.addPart(part("smil", "smil.xml", "application/smil", smil(imageName, hasText).toByteArray()))
        body.addPart(part("image", imageName, image.contentType, image.bytes))
        if (hasText) {
            body.addPart(
                part("text", "text.txt", "text/plain", text.toByteArray(Charsets.UTF_8)).apply {
                    charset = CharacterSets.UTF_8
                },
            )
        }

        val request = SendReq().apply {
            addTo(EncodedStringValue(to))
            if (!subject.isNullOrEmpty()) setSubject(EncodedStringValue(CharacterSets.UTF_8, subject.toByteArray(Charsets.UTF_8)))
            date = System.currentTimeMillis() / 1000
            messageClass = PduHeaders.MESSAGE_CLASS_PERSONAL_STR.toByteArray()
            expiry = EXPIRY_SECONDS
            priority = PduHeaders.PRIORITY_NORMAL
            deliveryReport = PduHeaders.VALUE_NO
            readReport = PduHeaders.VALUE_NO
            setBody(body)
            messageSize = (0 until body.partsNum).sumOf { body.getPart(it).dataLength }.toLong()
        }

        return PduComposer(context, request).make() ?: error("PduComposer failed to encode the M-Send.req")
    }

    private fun part(id: String, location: String, contentType: String, data: ByteArray) = PduPart().apply {
        contentId = "<$id>".toByteArray()
        contentLocation = location.toByteArray()
        name = location.toByteArray()
        this.contentType = contentType.toByteArray()
        this.data = data
    }

    private fun smil(imageName: String, hasText: Boolean): String {
        val textRegion = if (hasText) """<region id="Text" top="70%" left="0" height="30%" width="100%" fit="scroll"/>""" else ""
        val textRef = if (hasText) """<text src="text.txt" region="Text"/>""" else ""
        val imageHeight = if (hasText) "70%" else "100%"
        return """<smil><head><layout><root-layout/>""" +
            """<region id="Image" top="0" left="0" height="$imageHeight" width="100%" fit="meet"/>$textRegion""" +
            """</layout></head><body><par dur="5000ms"><img src="$imageName" region="Image"/>$textRef</par></body></smil>"""
    }

    private const val EXPIRY_SECONDS = 7L * 24 * 3600
}
