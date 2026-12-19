// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import local.tabletshare.lyra.TransferProof
import local.tabletshare.lyra.PendingBatch

/** All received types use the public Download root, never a media-specific folder. */
object ReceivedDownloads {
    class SaveException(cause: Exception) : IOException("无法保存到 Download 文件夹", cause)

    @JvmStatic
    @Throws(IOException::class)
    fun publish(context: Context, files: List<File>): List<Uri> =
        publishChecked(context,files).map { it.uri }

    internal class Saved(val uri:Uri, val proof:TransferProof)

    private fun create(resolver:ContentResolver,name:String):Uri {
        val ext=name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val values=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(MediaStore.MediaColumns.MIME_TYPE,mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val collection=MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return resolver.insert(collection,values) ?: throw IOException("无法创建下载文件")
    }

    private fun release(resolver:ContentResolver,rows:List<Uri>,grant:()->Unit) {
        checkInterrupted()
        if(rows.size==1) {
            val ready=ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) }
            grant()
            if(resolver.update(rows.single(),ready,null,null)!=1) throw IOException("未发布下载项")
        } else if(rows.isNotEmpty()){
            val operations=ArrayList(rows.map { uri ->
                ContentProviderOperation.newUpdate(uri).withValue(MediaStore.MediaColumns.IS_PENDING,0).withExpectedCount(1).build()
            })
            checkInterrupted()
            grant()
            resolver.applyBatch(MediaStore.AUTHORITY,operations)
        }
    }

    // MediaStore.VOLUME_EXTERNAL_PRIMARY is not Android/data/<package>/files.
    // Probing the latter can ask vold to mkdir it and fail on some systems even
    // though the public collection is mounted and writable. Never create a
    // test file, query unrelated rows, or substitute space from another disk.
    internal fun primaryAvailable(context:Context):Long {
        return try {
            val primary=context.getSystemService(StorageManager::class.java)?.primaryStorageVolume ?: return -1L
            if(primary.state!=Environment.MEDIA_MOUNTED) return -1L
            val root=primary.directory ?: return -1L
            StatFs(root.absolutePath).availableBytes
        } catch (_:RuntimeException) { -1L }
    }

    /** MiExpress writes authenticated blocks directly into fresh pending rows.
     * There is no second full-size cache file. Only the returned URIs are used. */
    internal fun pending(context:Context,grant:()->Unit):PendingBatch.Store<Uri> =
        object:PendingBatch.Store<Uri> {
            private val resolver=context.contentResolver
            override fun checkGrant() { checkInterrupted(); grant() }
            override fun available()=primaryAvailable(context)
            override fun insert(name:String)=create(resolver,name)
            override fun write(row:Uri):OutputStream {
                val fd=resolver.openFileDescriptor(row,"rwt") ?: throw IOException("无法打开下载文件")
                val sink=ParcelFileDescriptor.AutoCloseOutputStream(fd)
                return object:OutputStream(){
                    override fun write(b:Int)=sink.write(b)
                    override fun write(b:ByteArray,offset:Int,len:Int)=sink.write(b,offset,len)
                    override fun flush()=sink.flush()
                    override fun close(){
                        sink.use {
                            checkGrant()
                            it.flush()
                            it.fd.sync()
                        }
                    }
                }
            }
            override fun read(row:Uri):InputStream {
                val fd=resolver.openFileDescriptor(row,"r") ?: throw IOException("无法回读下载文件")
                return ParcelFileDescriptor.AutoCloseInputStream(fd)
            }
            override fun publish(rows:List<Uri>)=release(resolver,rows,::checkGrant)
            override fun discard(row:Uri){
                runCatching { resolver.delete(row,null,null) }
                    .onFailure { android.util.Log.w("TabletDirect","清理待发布下载项失败") }
            }
        }

    internal fun publishChecked(context: Context, files: List<File>,
                                received: List<ByteArray>? = null,
                                checkGrant: () -> Unit = {}): List<Saved> {
        val verified = ArrayList<Saved>()
        val resolver = context.contentResolver
        val created = ArrayList<Uri>()
        var phase = "核验队列"
        try {
            if (received != null && received.size != files.size) throw IOException("校验清单不完整")
            files.forEachIndexed { index, file ->
                checkInterrupted()
                checkGrant()
                if (!file.isFile) throw IOException("接收文件不存在")
                phase = "创建下载项"
                val uri=create(resolver,file.name)
                created.add(uri)
                val expected = file.length()
                phase = "打开下载项"
                val fd = resolver.openFileDescriptor(uri,"rwt") ?: throw IOException("无法打开下载文件")
                val proof = ParcelFileDescriptor.AutoCloseOutputStream(fd).use { output ->
                    phase = "复制缓存"
                    val receipt = file.inputStream().use { input ->
                        TransferProof.copy(file.name, expected, input, output) { checkGrant() }
                    }
                    phase = "同步到磁盘"
                    output.flush()
                    output.fd.sync()
                    receipt
                }
                phase = "网络摘要"
                if (received != null) proof.checkDigest(received[index])
                checkInterrupted()
                checkGrant()
                // Verify only this newly inserted pending row, never a path lookup.
                phase = "打开回读"
                val readFd = resolver.openFileDescriptor(uri,"r") ?: throw IOException("无法验证写入结果")
                ParcelFileDescriptor.AutoCloseInputStream(readFd).use { input ->
                    phase = "回读摘要"
                    proof.verify(input) { checkGrant() }
                }
                verified.add(Saved(uri,proof))
            }
            checkInterrupted()
            // Publish the whole batch only after every file has been copied successfully.
            phase = "发布下载项"
            release(resolver,created,checkGrant)
            return verified
        } catch (failure: Exception) {
            // Never log exception text (can include document names and URIs).
            android.util.Log.w("TabletDirect","下载保存停止："+phase+" "+failure.javaClass.simpleName)
            // Only these newly created rows belong to this transaction. Existing downloads
            // (including same-named files) are never overwritten or deleted.
            created.forEach { uri -> runCatching { resolver.delete(uri, null, null) } }
            throw SaveException(failure)
        }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("保存已取消")
    }

}
