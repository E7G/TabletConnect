// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/** Original SDK QR login -> signed STS exchange, with no password collection. */
public final class PassportClient implements AutoCloseable {
 public interface Listener {void qr(byte[] png,int seconds);void state(String text);}
 private final AccountHttp http=new AccountHttp();private volatile boolean closed;
 private final android.content.Context context;
 public PassportClient(android.content.Context context){this.context=context.getApplicationContext();}
 private static JSONObject json(byte[] body)throws Exception{
  String text=new String(body,StandardCharsets.UTF_8);if(text.startsWith("&&&START&&&"))text=text.substring(11);return new JSONObject(text);
 }
 public MiCredential login(Listener listener)throws Exception{
  android.content.SharedPreferences preferences=context.getSharedPreferences("mirror_device",0);
  String device=preferences.getString("passportDeviceId","");
  if(device.isEmpty()){device="android_"+java.util.UUID.randomUUID();if(!preferences.edit().putString("passportDeviceId",device).commit())throw new IOException("无法保存本平板登录标识");}
  http.setPassportDevice(device);
  listener.state("正在向小米申请登录二维码");
  JSONObject qr=json(http.get("https://account.xiaomi.com/longPolling/loginUrl?sid=miconnect&_qrsize=320&_json=true",false,20000,131072).body);
  if(qr.getInt("code")!=0)throw new IOException("申请二维码失败（"+qr.getInt("code")+"）");
  String poll=AccountHttp.checked(qr.getString("lp"),false).toString();
  int seconds=Math.max(30,Math.min(300,qr.optInt("timeout",300)));
  byte[] image=http.get(qr.getString("qr"),false,20000,524288).body;
  if(image.length<8||image[0]!=(byte)137||image[1]!=80||image[2]!=78||image[3]!=71)throw new IOException("登录二维码图片无效");
  listener.qr(image,seconds);listener.state("请用小米手机扫一扫，并在手机上确认登录");
  long end=System.nanoTime()+seconds*1_000_000_000L;
  while(!closed&&System.nanoTime()<end){
   AccountHttp.Reply reply;
   try{reply=http.get(poll,false,Math.max(1,Math.min(45000,(int)((end-System.nanoTime())/1_000_000L)+1)),262144);}catch(SocketTimeoutException timeout){continue;}
   JSONObject result=json(reply.body);int code=result.getInt("code");
   if(code!=0)throw new IOException("小米扫码登录未完成（"+code+"），请刷新二维码");
   if(result.optInt("securityStatus",0)!=0)throw new IOException("小米账号要求额外安全验证，请先在手机上完成验证后重试");
   String user=result.optString("userId",""),cuser=result.optString("cUserId","");
   JSONObject extension=result;
   if(result.optString("ssecurity","").isEmpty()){
    String pragma=reply.header("extension-pragma");if(!pragma.isEmpty())extension=new JSONObject(pragma);
   }
   String security=extension.getString("ssecurity");long nonce=extension.getLong("nonce");
   String callback=AccountHttp.checked(result.getString("location"),true).toString();
   if(!"sts-idm.api.io.mi.com".equals(new URI(callback).getHost()))throw new IOException("登录响应未指向 miconnect 服务");
   listener.state("手机已确认，正在取得互联服务凭据");
   String sign=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(("nonce="+nonce+"&"+security).getBytes(StandardCharsets.UTF_8)));
   String target=callback+(callback.contains("?")?"&":"?")+"clientSign="+URLEncoder.encode(sign,"UTF-8")+"&_userIdNeedEncrypt=true";
   http.get(target,true,20000,262144);
   String token=http.cookie(callback,"miconnect_serviceToken");if(token.isEmpty())token=http.cookie(callback,"serviceToken");
   if(cuser.isEmpty())cuser=http.cookie(callback,"cUserId");
   if(closed)throw new InterruptedIOException("登录已取消");
   return new MiCredential(user,cuser,token,security,result.optString("nickName",result.optString("userName","")),result.optString("portrait",result.optString("avatarUrl","")));
  }
  throw new IOException(closed?"登录已取消":"二维码已过期，请刷新");
 }
 @Override public void close(){closed=true;http.close();}
}
