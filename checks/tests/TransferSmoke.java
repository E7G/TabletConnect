// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
import local.tabletshare.FileTransfer;
import java.net.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;

public class TransferSmoke {
    public static void main(String[] args) throws Exception {
        InetAddress addr = InetAddress.getLoopbackAddress();
        Path dest = Files.createTempDirectory("transfer-smoke-");
        byte[] input = new byte[120000];
        new Random(42).nextBytes(input);
        List<FileTransfer.Source> files = Arrays.asList(new FileTransfer.Source("sample.bin", null, input.length, () -> new ByteArrayInputStream(input)), new FileTransfer.Source("sample.bin", "text/plain", 0, () -> new ByteArrayInputStream(new byte[0])));
        String id = FileTransfer.newSessionId();
        try (FileTransfer.Sender sender = FileTransfer.startSender(addr, null, id, "send001", "Example", files, null)) {
            List<File> got = FileTransfer.receive(addr, addr, sender.port(), id, "send001", sender.certificateSha256(), false, dest.toFile(), offer -> offer.authenticated && offer.count == 2 && offer.size == input.length, null);
            if (got.size() != 2 || !Arrays.equals(input, Files.readAllBytes(got.get(0).toPath())) || got.get(1).length() != 0 || got.get(0).equals(got.get(1))) throw new AssertionError("Transfer mismatch");
            sender.await();
            System.out.println("PASS: pinned send/receive, ZIP bytes, duplicate filename, empty file");
        }
        try (FileTransfer.Sender sender = FileTransfer.startSender(addr, addr, id, "send001", "Example", files, null)) {
            List<File> got = FileTransfer.receive(addr, addr, sender.port(), null, "send001", null, true, dest.toFile(), offer -> !offer.authenticated, null);
            if (got.size() != 2 || !Arrays.equals(input, Files.readAllBytes(got.get(0).toPath()))) throw new AssertionError("Legacy transfer mismatch");
            sender.await();
            System.out.println("PASS: unpinned legacy transfer with negotiated sender ID");
        }
        try (FileTransfer.Sender sender = FileTransfer.startSender(addr, addr, id, "send001", "Example", files, null)) {
            try { FileTransfer.receive(addr, addr, sender.port(), null, "send001", null, true, dest.toFile(), offer -> { if (offer.authenticated) throw new AssertionError("Legacy unexpectedly authenticated"); return false; }, null); throw new AssertionError("Accepted despite rejection"); }
            catch (FileTransfer.RejectedException expected) {}
            try { sender.await(); throw new AssertionError("Missing sender rejection"); }
            catch (FileTransfer.RejectedException expected) {}
            System.out.println("PASS: rejection observed on both ends");
        }
        try (FileTransfer.Sender sender = FileTransfer.startSender(addr, addr, id, "Example", files, null)) {
            try { FileTransfer.receive(addr, addr, sender.port(), id, new byte[32], false, dest.toFile(), offer -> { throw new AssertionError("Bad pin reached acceptance"); }, null); throw new AssertionError("Bad pin accepted"); }
            catch (javax.net.ssl.SSLHandshakeException expected) {}
            System.out.println("PASS: wrong pin rejected before acceptance");
        }
        try { FileTransfer.startSender(addr, addr, id, "Example", Arrays.asList(new FileTransfer.Source("../bad", null, 0, () -> new ByteArrayInputStream(new byte[0]))), null); throw new AssertionError("Unsafe filename accepted"); }
        catch(IOException expected) {}
        System.out.println("PASS: unsafe local archive name refused");
        java.lang.reflect.Constructor<FileTransfer.Offer> constructor = FileTransfer.Offer.class.getDeclaredConstructor(String.class,String.class,String.class,String.class,int.class,long.class,boolean.class);
        constructor.setAccessible(true);
        FileTransfer.Offer offer=constructor.newInstance(id,"Example","sample.bin","application/octet-stream",1,3L,false);
        java.lang.reflect.Method extract=FileTransfer.class.getDeclaredMethod("extract",File.class,File.class,FileTransfer.Offer.class,FileTransfer.Progress.class,List.class,List.class);extract.setAccessible(true);
        for(boolean malicious:new boolean[]{false,true}){
            Path dir=Files.createTempDirectory("tar-test-");File tar=dir.resolve("test.tar").toFile();byte[] h=new byte[512];
            byte[] name=(malicious?"0/../bad":"0/sample.bin").getBytes("UTF-8");System.arraycopy(name,0,h,0,name.length);
            byte[] size="00000000003\0".getBytes("US-ASCII");System.arraycopy(size,0,h,124,size.length);h[156]='0';Arrays.fill(h,148,156,(byte)32);int sum=0;for(byte b:h)sum+=b&255;byte[] cs=String.format("%06o\0 ",sum).getBytes("US-ASCII");System.arraycopy(cs,0,h,148,8);
            try(OutputStream out=new FileOutputStream(tar)){out.write(h);out.write(new byte[]{1,2,3});out.write(new byte[509+1024]);}
            List<File> got=new ArrayList<>();try{extract.invoke(null,tar,dir.toFile(),offer,(FileTransfer.Progress)(n,t)->{},got,new ArrayList<File>());if(malicious)throw new AssertionError("Unsafe TAR accepted");if(!Arrays.equals(Files.readAllBytes(got.get(0).toPath()),new byte[]{1,2,3}))throw new AssertionError("TAR content mismatch");}catch(java.lang.reflect.InvocationTargetException e){if(!malicious||!(e.getCause() instanceof IOException))throw e;}
        }
        System.out.println("PASS: TAR bytes and path traversal refusal");
    }
}
