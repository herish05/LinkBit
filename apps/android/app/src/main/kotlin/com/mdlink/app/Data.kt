package com.mdlink.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import com.mdlink.core.TlsIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal

@Entity(tableName = "devices")
data class DeviceRow(
    @PrimaryKey val id: String, val name: String, val kind: String, val os: String,
    val alias: String? = null, val pairedAt: Long, val lastSeen: Long, val autoAccept: Boolean = false, val endpoint: String? = null,
)

/** `data` is a TransferRecord as JSON. */
@Entity(tableName = "transfers")
data class TransferRow(@PrimaryKey val id: String, val created: Long, val data: String)

@Dao
interface LinkDao {
    @Query("SELECT * FROM devices ORDER BY lastSeen DESC") fun devices(): List<DeviceRow>
    @Query("SELECT * FROM devices WHERE id=:id") fun device(id: String): DeviceRow?
    @Upsert fun put(d: DeviceRow)
    @Query("DELETE FROM devices WHERE id=:id") fun forget(id: String)
    @Query("SELECT * FROM transfers ORDER BY created DESC LIMIT 500") fun transfers(): List<TransferRow>
    @Upsert fun put(t: TransferRow)
    @Query("DELETE FROM transfers WHERE id IN (:ids)") fun deleteTransfers(ids: List<String>)
}

@Database(entities = [DeviceRow::class, TransferRow::class], version = 1, exportSchema = false)
abstract class LinkDb : RoomDatabase() {
    abstract fun dao(): LinkDao

    companion object {
        fun open(c: Context) = Room.databaseBuilder(c, LinkDb::class.java, "mdlink.db").build()
    }
}

private val Context.store by preferencesDataStore("settings")

data class Prefs(
    val name: String, val theme: String = "dark", val acceptClipboard: Boolean = true,
    /** Folders the user granted through the system picker. */
    val folders: Set<String> = emptySet(),
    val background: Boolean = true,
    /** Show notifications and playing media on paired computers, once Android allows it. */
    val notes: Boolean = true,
    /** The user put the setup card away. */
    val setupDone: Boolean = false,
    /** Grab and drop by hand; the camera also looks while nothing is held elsewhere; waves and two fingers count. */
    val hand: Boolean = false, val handWatch: Boolean = true, val handMore: Boolean = false,
)

class PrefStore(private val c: Context) {
    private val name = stringPreferencesKey("name")
    private val theme = stringPreferencesKey("theme")
    private val clip = booleanPreferencesKey("accept_clipboard")
    private val folders = stringSetPreferencesKey("folders")
    private val background = booleanPreferencesKey("background")
    private val notes = booleanPreferencesKey("notes")
    private val setup = booleanPreferencesKey("setup_done")
    private val hand = booleanPreferencesKey("hand")
    private val handWatch = booleanPreferencesKey("hand_watch")
    private val handMore = booleanPreferencesKey("hand_more")

    private fun defaultName(): String =
        android.provider.Settings.Global.getString(c.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL

    val flow: Flow<Prefs> = c.store.data.map {
        Prefs(it[name] ?: defaultName(), it[theme] ?: "dark", it[clip] ?: true, it[folders].orEmpty(), it[background] ?: true, it[notes] ?: true, it[setup] ?: false,
            it[hand] ?: false, it[handWatch] ?: true, it[handMore] ?: false)
    }

    suspend fun save(p: Prefs) {
        c.store.edit {
            it[name] = p.name.trim().take(64).ifBlank { defaultName() }
            it[theme] = p.theme; it[clip] = p.acceptClipboard; it[folders] = p.folders; it[background] = p.background; it[notes] = p.notes; it[setup] = p.setupDone
            it[hand] = p.hand; it[handWatch] = p.handWatch; it[handMore] = p.handMore
        }
    }
}

/** The private key is created inside the Android Keystore and cannot be exported. */
object KeystoreIdentity {
    private const val ALIAS = "mdlink-identity-v1"

    fun load(): TlsIdentity {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            val now = System.currentTimeMillis()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        // TLS signs digests it computed itself, hence NONE as well.
                        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                        .setCertificateSubject(X500Principal("CN=mdlink"))
                        .setCertificateSerialNumber(BigInteger.valueOf(now))
                        .setCertificateNotBefore(Date(now - 86_400_000L))
                        .setCertificateNotAfter(Date(now + 50L * 365 * 86_400_000L))
                        .build(),
                )
                generateKeyPair()
            }
        }
        return TlsIdentity(ks.getCertificate(ALIAS) as X509Certificate, ks.getKey(ALIAS, null) as PrivateKey)
    }
}
