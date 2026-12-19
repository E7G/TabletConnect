// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.app.KeyguardManager
import android.content.*
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import local.tabletshare.lyra.ClipImage
import local.tabletshare.lyra.TransferProof

/** One read-only PNG, not a file browser. The URI never contains the phone's
 * name, file name or a disk path. No URI survives a process restart. */
class PasteImageProvider : ContentProvider() {
    private class Published(val uri:Uri,val image:File,val start:Long)
    companion object {
        private const val FOLDER="clipboard-png-v1"
        private const val MIME="image/png"
        private val handler=Handler(Looper.getMainLooper())
        @Volatile private var current:Published?=null

        private fun unlocked(c:Context)=c.getSystemService(PowerManager::class.java).isInteractive&&
            !c.getSystemService(KeyguardManager::class.java).isDeviceLocked

        // Called off the UI thread, on a private staged file after the final
        // authenticated chunk. Normalize pixels and discard the remote metadata.
        internal fun prepare(c:Context,source:File,code:Int,size:Long,hash:ByteArray,live:()->Unit):File {
            live()
            require(ClipImage.eligible(code,size)&&source.length()==size)
            source.inputStream().use { input ->
                TransferProof.copy("image",size,input,null,Runnable { live() }).checkDigest(hash)
            }
            val folder=File(c.cacheDir,FOLDER)
            check((folder.isDirectory||folder.mkdir())&&folder.usableSpace>(52L shl 20))
            val output=File.createTempFile("paste-",".png",folder)
            var ready=false
            try{
                live()
                val bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)){ decoder,info,_ ->
                    live()
                    require(ClipImage.accepts(code,info.mimeType,info.size.width,info.size.height,info.isAnimated))
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                    decoder.setOnPartialImageListener { false }
                }
                try{
                    live()
                    output.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                    check(output.length() in 1L..(40L shl 20))
                    live()
                }finally{bitmap.recycle()}
                ready=true
                return output
            }finally{if(!ready)output.delete()}
        }
        private fun retire(c:Context,entry:Published){
            if(current===entry)current=null
            runCatching { c.revokeUriPermission(entry.uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            entry.image.delete()
        }
        // Called only on the UI thread following a specific image-copy tap.
        // Never read the old clip or clear a later clip when this lease expires.
        internal fun publish(c:Context,image:File,valid:()->Boolean){
            check(Looper.myLooper()==Looper.getMainLooper()&&unlocked(c)&&image.isFile)
            val uri=Uri.Builder().scheme("content").authority(c.packageName+".paste")
                .appendPath(UUID.randomUUID().toString()).build()
            val clip=ClipData("图片",arrayOf(MIME),ClipData.Item(uri)).apply{
                description.extras=PersistableBundle().apply{putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true)}
            }
            val old=current
            val next=Published(uri,image,SystemClock.elapsedRealtime())
            check(valid()&&unlocked(c))
            current=next
            try{
                c.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            }catch(e:Exception){
                current=old
                throw e
            }
            if(old!=null)retire(c,old)
            handler.postDelayed({if(current===next)retire(c,next)},ClipImage.LIFETIME_MS)
        }
    }
    override fun onCreate():Boolean {
        // Only our own ephemeral PNGs. A killed process lost its URI bindings.
        File(requireNotNull(context).cacheDir,FOLDER).listFiles()?.forEach{
            if(it.name.startsWith("paste-")&&it.name.endsWith(".png")&&it.isFile)it.delete()
        }
        return true
    }
    private fun find(uri:Uri):File? {
        val p=current?:return null
        if(uri!=p.uri||!ClipImage.available(p.start,SystemClock.elapsedRealtime(),unlocked(context?:return null)))return null
        return p.image.takeIf{it.isFile&&current===p}
    }
    override fun getType(uri:Uri):String?=if(find(uri)!=null)MIME else null
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        if(mode!="r")throw FileNotFoundException()
        val image=find(uri)?:throw FileNotFoundException()
        return ParcelFileDescriptor.open(image,ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor? {
        val image=find(uri)?:return null
        val names=arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        val cols=names.filter { projection==null||projection.contains(it) }.toTypedArray()
        return MatrixCursor(cols,1).apply {
            val row=newRow()
            for(name in cols)row.add(if(name==OpenableColumns.DISPLAY_NAME)"image.png" else image.length())
        }
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
