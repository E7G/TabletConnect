// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;

/** Prepare the PC-facing display names before the user approves the batch.
 * Never open or rename the original documents. */
public final class PcFileBatch {
    private PcFileBatch() {}

    private static String key(String name) {
        return Normalizer.normalize(name,Normalizer.Form.NFC).toUpperCase(Locale.ROOT);
    }

    private static String suffix(String original,int index) throws IOException {
        int dot=original.lastIndexOf('.');
        String stem=dot>0?original.substring(0,dot):original;
        String tail=" ("+index+")"+(dot>0?original.substring(dot):"");
        int bytes=240-tail.getBytes(StandardCharsets.UTF_8).length;
        while(!stem.isEmpty() && stem.getBytes(StandardCharsets.UTF_8).length>bytes)
            stem=stem.substring(0,stem.offsetByCodePoints(stem.length(),-1));
        String result=stem+tail;
        if(stem.isEmpty() || !FileTransfer.safeName(result))
            throw new IOException("重名文件的扩展名过长，请分批发送");
        return result;
    }

    public static List<FileTransfer.Source> prepare(List<FileTransfer.Source> sources) throws IOException {
        if(sources.isEmpty() || sources.size()>256)throw new IOException("请选择 1 至 256 个文件");
        Set<String> reserved=new HashSet<>(),used=new HashSet<>();
        long remaining=16L*1024*1024*1024;
        for(FileTransfer.Source source:sources){
            if(source==null || !FileTransfer.safeName(source.name) ||
                source.name.startsWith(".") || source.name.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³]) +\\..*"))
                throw new IOException("含电脑无法使用的文件名，请重命名后重试");
            if(source.size<0 || source.size>remaining)throw new IOException("无法读取大小或总量超过 16 GB");
            remaining-=source.size;
            reserved.add(key(source.name));
        }
        List<FileTransfer.Source> result=new ArrayList<>(sources.size());
        Map<String,Integer> next=new HashMap<>();
        for(FileTransfer.Source source:sources){
            String name=source.name,base=key(name);
            if(used.add(base)){result.add(source);continue;}
            int index=next.getOrDefault(base,1);
            do {name=suffix(source.name,index++);}
            while(reserved.contains(key(name)) || !used.add(key(name)));
            next.put(base,index);
            result.add(new FileTransfer.Source(name,source.mimeType,source.size,source::openStream));
        }
        return Collections.unmodifiableList(result);
    }
}
