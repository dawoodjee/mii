import CryptoKit
import Foundation

/// Locks a report before it goes to the server as a link: see seal in ../../../src/commonMain/kotlin/mii/Device.kt.
func seal(text: Data, secret: String) -> Data? {
    let key = SymmetricKey(data: SHA256.hash(data: Data(secret.utf8)))
    return try? AES.GCM.seal(text, using: key).combined
}
