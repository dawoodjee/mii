package mii

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** What the tests choose as a photo. */
var testPhoto = ByteArray(0)

@Composable
actual fun photoPicker(then: (ByteArray) -> Unit): () -> Unit = { then(testPhoto) }

/** What the tests choose as a file. */
var testFile = ByteArray(0)

@Composable
actual fun filePicker(then: (ByteArray) -> Unit): () -> Unit = { then(testFile) }

/** Lets the tests hold a barcode in front of the camera. */
var testCamera: (String) -> Unit = {}

@Composable
actual fun Camera(modifier: Modifier, found: (String) -> Unit, problem: (String) -> Unit) {
    testCamera = found
    Box(modifier)
}
