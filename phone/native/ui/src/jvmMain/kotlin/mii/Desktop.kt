package mii

import androidx.compose.runtime.Composable

/** What the tests choose as a photo. */
var testPhoto = ByteArray(0)

@Composable
actual fun photoPicker(then: (ByteArray) -> Unit): () -> Unit = { then(testPhoto) }
