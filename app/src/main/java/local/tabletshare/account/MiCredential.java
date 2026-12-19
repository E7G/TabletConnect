// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import java.util.Base64;

/** miconnect-only credentials, never an OAuth access token or a device certificate. */
public final class MiCredential {
 public final String userId,cUserId,serviceToken,security;
 public final String displayName,avatarUrl;
 public MiCredential(String userId,String cUserId,String serviceToken,String security){
  this(userId,cUserId,serviceToken,security,"","");
 }
 public MiCredential(String userId,String cUserId,String serviceToken,String security,String displayName,String avatarUrl){
  this.userId=field(userId);this.cUserId=field(cUserId);this.serviceToken=field(serviceToken);this.security=field(security);
  this.displayName=displayName==null?"":displayName.substring(0,Math.min(80,displayName.length()));this.avatarUrl=avatarUrl==null?"":avatarUrl.substring(0,Math.min(2048,avatarUrl.length()));
  if(!userId.matches("[0-9]{1,32}"))throw new IllegalArgumentException("账号标识无效");
  byte[] key=Base64.getDecoder().decode(security);if(key.length<16||key.length>64)throw new IllegalArgumentException("账号服务密钥无效");
 }
 private static String field(String value){if(value==null||value.isEmpty()||value.length()>8192||value.indexOf('\r')>=0||value.indexOf('\n')>=0||value.indexOf(';')>=0)throw new IllegalArgumentException("账号服务凭据不完整");return value;}
 public String maskedUser(){return userId.length()<5?"****":"****"+userId.substring(userId.length()-4);}
 @Override public String toString(){return "MiCredential(miconnect, redacted)";}
}
