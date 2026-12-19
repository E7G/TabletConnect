// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/** Only aggregate, verified state on this surface. Never use peer names,
 * nearby discovery counts, clipboard contents, file names or account data. */
public final class CenterTileStatus {
    private CenterTileStatus(){}
    public static String subtitle(boolean locked, int verified, boolean connecting,
                                  boolean saved, boolean files, boolean text) {
        if (locked) return "解锁后查看";
        if (verified>0) {
            if (files) return "文件待确认";
            if (text) return "正在接收文字";
            return "已同步 "+verified+" 台";
        }
        if (connecting) return "正在验证";
        if (saved) return "等待上线";
        return "打开设备中心";
    }
}
