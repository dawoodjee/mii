package mii

import kotlin.test.*
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import platform.CoreGraphics.*
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.UIKit.*

/** The parts that are different on an iPhone: its storage, and how it checks a PIN. The screens are tested on the JVM. */
class IosTest {
    private val database = NSTemporaryDirectory() + NSUUID().UUIDString + ".db"

    private fun CoroutineScope.phone() = Phone(object : Platform by Ios { override val database = this@IosTest.database }, this)

    private class NoScreen : Screen {
        override fun changed() = Unit
        override fun cutOff(name: String) = Unit
        override fun usersForgotten() = Unit
        override fun paidTwice(text: String) = Unit
    }

    @Test
    fun aPinIsTheSameOnEveryPhone() = runTest {
        // From Python's hashlib.pbkdf2_hmac("sha256", b"1234", b"salt", 200_000).
        assertEquals("2c34bd59e11acd18501fdd1380685dea89189c12b6953dd71f3769cae567b5f3", phone().hashPin("1234", "salt"))
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun aPhotoIsCutSmall() {
        val wide = UIGraphicsImageRenderer(CGSizeMake(800.0, 400.0)).JPEGDataWithCompressionQuality(0.9) { UIColor.redColor.setFill(); it!!.fillRect(CGRectMake(0.0, 0.0, 800.0, 400.0)) }
        val small = UIImage.imageWithData(Ios.thumbnail(wide.toBytes())!!.toData())!!
        assertEquals(PHOTO_SIDE.toDouble() to PHOTO_SIDE.toDouble(), small.size.useContents { width to height })
        assertNull(Ios.thumbnail("no picture".encodeToByteArray()))
    }

    @Test
    fun aSaleIsStillThereAfterTheAppWasClosed() = runTest {
        val phone = phone()
        val till = Till(phone, NoScreen()).apply { open() }
        till.addFirstUser("Mary", "1234")
        till.save(till.shop.saveItem(Item("", "Coke 500ml", "Drinks", "Nos", 1500)).saveMethod(PayMethod("cash", PayType.CASH)))
        till.save(till.shop.change(WALK_IN, "Coke 500ml", 2, till.stamp()))
        assertNotNull(till.pay(till.shop.openSale(WALK_IN)!!, "cash"))
        phone.close()
        val again = Till(phone(), NoScreen()).apply { open() }
        assertEquals(till.shop, again.shop)
        assertEquals(3000, again.shop.sales.values.single().total)
        assertFalse(again.signIn(again.users.single(), "1111"))
        assertTrue(again.signIn(again.users.single(), "1234"))
    }
}
