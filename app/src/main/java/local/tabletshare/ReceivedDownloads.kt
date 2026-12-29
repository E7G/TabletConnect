// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContentUris
import android.content.Intent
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
import java.util.WeakHashMap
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

    // Identity keys: two files of the same name and digest can have different
    // rows. Keep no history and never resolve a row by a peer-supplied name.
    private val published = WeakHashMap<TransferProof,Uri>()
    private fun rememberPublished(row:Uri,proof:TransferProof) {
        synchronized(published){ published[proof]=row }
    }
    internal data class Download(val uri:Uri,val name:String,val type:String?,val generation:Long)
    private val viewTypes=setOf("text/plain","application/pdf","image/jpeg","image/png",
        "image/webp","image/gif","image/heic","video/mp4","video/webm","audio/mpeg","audio/mp4","audio/ogg")
    // Called only on IO from a visible receipt. Never load other downloads or
    // grant access to a pending, foreign, moved or resized item.
    internal fun lookup(context:Context,proof:TransferProof):Download? {
        val row=synchronized(published){published[proof]}?:return null
        return try {
            val id=ContentUris.parseId(row)
            val root=MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            if(id<=0||ContentUris.withAppendedId(root,id)!=row)return null
            val cols=arrayOf(MediaStore.MediaColumns._ID,MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.SIZE,MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,MediaStore.MediaColumns.GENERATION_MODIFIED,
                MediaStore.MediaColumns.IS_TRASHED)
            context.contentResolver.query(row,cols,null,null,null)?.use { c ->
                if(!c.moveToFirst()||c.count!=1||cols.indices.any{c.isNull(it)}||
                    c.getLong(0)!=id||c.getInt(1)!=0||c.getString(2)!=context.packageName||
                    c.getString(3)!=Environment.DIRECTORY_DOWNLOADS+"/"||c.getLong(4)!=proof.size||
                    c.getInt(8)!=0)return null
                val name=c.getString(5)
                if(name.isBlank()||name.startsWith('.')||name.length>255||
                    name.any{it=='/'||it=='\\'||it.isISOControl()||it.category==CharCategory.FORMAT})return null
                val ext=name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                Download(row,name,mime?.takeIf{it in viewTypes&&it==c.getString(6)},c.getLong(7))
            }
        }catch(_:Exception){null}
    }
    internal fun chooser(context:Context,proof:TransferProof,shown:Download):Intent? {
        if(shown.type==null||lookup(context,proof)!=shown)return null
        val view=Intent(Intent.ACTION_VIEW).setDataAndType(shown.uri,shown.type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(view,"选择应用打开")
    }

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

    // No collection queries or lookups by name. The provider may have
    // published the files despite the caller not receiving the IPC response.
    private class Publication(context:Context):PendingBatch.Publication<Uri>{
        private val resolver=context.contentResolver
        private val owner=context.packageName
        override fun state(row:Uri):PendingBatch.State {
            val unknown=PendingBatch.State.UNKNOWN
            return try {
                val id=android.content.ContentUris.parseId(row)
                val columns=arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
                resolver.query(row,columns,null,null,null)?.use { c ->
                    if(!c.moveToFirst()||c.count!=1||c.isNull(0)||c.getLong(0)!=id||
                        c.isNull(1)||c.getString(2)!=owner)unknown
                    else when(c.getInt(1)){
                        1->PendingBatch.State.PENDING
                        0->PendingBatch.State.PUBLISHED
                        else->unknown
                    }
                }?:unknown
            }catch(_:Exception){unknown}
        }
        override fun deleteIfPending(row:Uri){
            // Recheck at mutation time too; never fall back to an unconditional delete.
            resolver.delete(row, "${MediaStore.MediaColumns.IS_PENDING}=? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?",
                arrayOf("1",owner))
        }
        fun rollback(row:Uri){
            try{discard(row)}catch(_:Exception){android.util.Log.w("TabletDirect","清理待发布下载项失败")}
        }
    }

    private fun release(resolver:ContentResolver,rows:List<Uri>,publication:Publication,grant:()->Unit) {
        checkInterrupted()
        if(rows.size==1) {
            val ready=ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) }
            grant()
            try{
                if(resolver.update(rows.single(),ready,null,null)!=1) throw IOException("未发布下载项")
            }catch(e:Exception){publication.reconcile(rows,e)}
        } else if(rows.isNotEmpty()){
            val operations=ArrayList(rows.map { uri ->
                ContentProviderOperation.newUpdate(uri).withValue(MediaStore.MediaColumns.IS_PENDING,0).withExpectedCount(1).build()
            })
            checkInterrupted()
            grant()
            try{
                val result=resolver.applyBatch(MediaStore.AUTHORITY,operations)
                if(result.size!=rows.size||result.any{it.count!=1})throw IOException("发布结果不完整")
            }catch(e:Exception){publication.reconcile(rows,e)}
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
            private val publication=Publication(context)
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
            override fun publish(rows:List<Uri>)=release(resolver,rows,publication,::checkGrant)
            override fun rememberPublished(row:Uri,proof:TransferProof)=ReceivedDownloads.rememberPublished(row,proof)
            override fun discard(row:Uri)=publication.rollback(row)
        }

    internal fun publishChecked(context: Context, files: List<File>,
                                received: List<ByteArray>? = null,
                                checkGrant: () -> Unit = {}): List<Saved> {
        val verified = ArrayList<Saved>()
        val resolver = context.contentResolver
        val created = ArrayList<Uri>()
        val publication=Publication(context)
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
            release(resolver,created,publication,checkGrant)
            verified.forEach{rememberPublished(it.uri,it.proof)}
            return verified
        } catch (failure: Exception) {
            // Never log exception text (can include document names and URIs).
            android.util.Log.w("TabletDirect","下载保存停止："+phase+" "+failure.javaClass.simpleName)
            // Only these newly created rows belong to this transaction. Existing downloads
            // (including same-named files) are never overwritten or deleted.
            val interrupted=Thread.interrupted()
            try{created.forEach(publication::rollback)}
            finally{if(interrupted)Thread.currentThread().interrupt()}
            if(failure is PendingBatch.PublicationUnknown)throw failure
            throw SaveException(failure)
        }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("保存已取消")
    }

}
