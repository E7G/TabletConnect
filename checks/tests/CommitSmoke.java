// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
import local.tabletshare.FileTransfer;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Final storage failures must never be reported to the sender as a successful transfer. */
public final class CommitSmoke {
    public static void main(String[] args) throws Exception {
        InetAddress address=InetAddress.getLoopbackAddress();
        Path dest=Files.createTempDirectory("receive-commit-");
        List<FileTransfer.Source> sources=Collections.singletonList(new FileTransfer.Source("commit.bin",null,3,()->new ByteArrayInputStream(new byte[]{1,2,3})));
        for(boolean fail:new boolean[]{false,true}){
            String id=FileTransfer.newSessionId();AtomicBoolean committed=new AtomicBoolean();
            try(FileTransfer.Sender sender=FileTransfer.startSender(address,address,id,"sender","Test",sources,null)){
                try{
                    FileTransfer.receive(address,address,sender.port(),id,"sender",sender.certificateSha256(),false,dest.toFile(),offer->true,null,false,files->{
                        if(!Arrays.equals(Files.readAllBytes(files.get(0).toPath()),new byte[]{1,2,3}))throw new AssertionError("Commit saw unverified contents");
                        committed.set(true);if(fail)throw new IOException("fixture storage failure");
                    });
                    if(fail)throw new AssertionError("Storage failure was ignored");
                }catch(IOException e){if(!fail||!e.getMessage().equals("fixture storage failure"))throw e;}
                if(!committed.get())throw new AssertionError("Storage callback was skipped");
                try{sender.await();if(fail)throw new AssertionError("Sender received success despite storage failure");}
                catch(IOException e){if(!fail)throw e;}
                System.out.println("PASS "+(fail?"FAILED_STORAGE_REJECTS_SENDER_COMPLETION":"VERIFIED_STORAGE_PRECEDES_SUCCESS"));
            }
        }
    }
}
