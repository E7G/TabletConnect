// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.net.*;
import java.util.*;

/** Isolated cookie jar and strictly scoped HTTPS transport for Xiaomi account login. */
public final class AccountHttp implements AutoCloseable {
 private final CookieManager cookies=new CookieManager(null,CookiePolicy.ACCEPT_ORIGINAL_SERVER);
 private volatile boolean closed;
 private volatile HttpsURLConnection active;
 public void setPassportDevice(String deviceId)throws IOException{
  if(closed)throw new InterruptedIOException("登录已取消");
  if(deviceId==null||!deviceId.matches("android_[0-9a-f-]{36}"))throw new IOException("本平板登录设备标识无效");
  HttpCookie cookie=new HttpCookie("deviceId",deviceId);cookie.setVersion(0);cookie.setDomain(".account.xiaomi.com");cookie.setPath("/");cookie.setSecure(true);
  cookies.getCookieStore().add(URI.create("https://account.xiaomi.com/"),cookie);
  // XMPassport.D -> d2.r.h -> d2.r.a also adds deviceId to the STS exchange.
  // Scope our installation identifier to this exact service host, not all io.mi.com.
  HttpCookie stsDevice=new HttpCookie("deviceId",deviceId);stsDevice.setVersion(0);stsDevice.setDomain("sts-idm.api.io.mi.com");stsDevice.setPath("/");stsDevice.setSecure(true);
  cookies.getCookieStore().add(URI.create("https://sts-idm.api.io.mi.com/"),stsDevice);
 }
 public static final class Reply {
  public final byte[] body;public final Map<String,List<String>> headers;
  Reply(byte[] body,Map<String,List<String>> headers){this.body=body;this.headers=headers;}
  public String header(String name){for(Map.Entry<String,List<String>> e:headers.entrySet())if(name.equalsIgnoreCase(e.getKey())&&!e.getValue().isEmpty())return e.getValue().get(0);return "";}
 }
 public static URI checked(String raw,boolean sts) throws IOException {
  try{
   URI uri=new URI(raw);String host=uri.getHost();
   boolean allowed=host!=null&&(host.equals("account.xiaomi.com")||host.endsWith(".account.xiaomi.com")||(sts&&host.equals("sts-idm.api.io.mi.com")));
   if(!allowed||!"https".equals(uri.getScheme())||uri.getUserInfo()!=null||(uri.getPort()!=-1&&uri.getPort()!=443)||uri.getFragment()!=null)throw new IOException("账号服务器返回了不受支持的地址");
   return uri;
  }catch(URISyntaxException e){throw new IOException("账号服务器地址无效");}
 }
 public Reply get(String raw,boolean sts,int timeout,int limit) throws IOException {
  URI uri=checked(raw,sts);
  for(int redirect=0;redirect<5;redirect++){
   if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException("登录已取消");
   HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection();active=c;
   try{
    if(closed)throw new InterruptedIOException("登录已取消");
    c.setConnectTimeout(15000);c.setReadTimeout(timeout);c.setInstanceFollowRedirects(false);
    c.setRequestProperty("User-Agent","TabletShare/0.3 (Android; miconnect)");
    for(Map.Entry<String,List<String>> e:cookies.get(uri,Collections.emptyMap()).entrySet())c.setRequestProperty(e.getKey(),String.join("; ",e.getValue()));
    int status=c.getResponseCode();cookies.put(uri,c.getHeaderFields());
    if(status>=300&&status<400){String location=c.getHeaderField("Location");if(location==null)throw new IOException("账号响应缺少跳转地址");uri=checked(uri.resolve(location).toString(),sts);continue;}
    if(status!=200)throw new IOException("账号服务器 HTTP "+status);
    ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){
     byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(closed)throw new InterruptedIOException("登录已取消");if(out.size()+n>limit)throw new IOException("账号响应超出大小限制");out.write(b,0,n);}
    }
    return new Reply(out.toByteArray(),c.getHeaderFields());
   }finally{c.disconnect();active=null;}
  }
  throw new IOException("账号服务器跳转次数过多");
 }
 public String cookie(String raw,String name)throws IOException{
  URI uri=checked(raw,true);for(HttpCookie c:cookies.getCookieStore().get(uri))if(c.getName().equals(name)&&!c.hasExpired())return c.getValue();return "";
 }
 public Reply postIdm(String path,MiCredential credential,IdmEnvelope envelope)throws IOException{
  if(!path.equals("/appgateway/miot/miconnect_server/MiconnectService/common/lv2Cert")&&!path.equals("/appgateway/miot/miconnect_server/MiconnectService/common/lyra/getCert"))throw new IOException("不支持的互联服务接口");
  if(closed)throw new InterruptedIOException("连接已取消");
  HttpsURLConnection c=(HttpsURLConnection)new URL("https://idm.api.io.mi.com/app"+path).openConnection();active=c;
  try{
   if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException("连接已取消");
   c.setConnectTimeout(15000);c.setReadTimeout(25000);c.setInstanceFollowRedirects(false);c.setRequestMethod("POST");c.setDoOutput(true);
   c.setRequestProperty("User-Agent","IDM");c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
   c.setRequestProperty("X-XIAOMI-PROTOCAL-FLAG","PROTOCAL-HTTPS");c.setRequestProperty("MIOT-ENCRYPT-ALGORITHM","ENCRYPT-AES");c.setRequestProperty("SHA-ALGORITHM","HASH-SHA256");
   c.setRequestProperty("Cookie","serviceToken="+credential.serviceToken+"; cUserId="+credential.cUserId);
   String body="_nonce="+URLEncoder.encode(envelope.nonce,"UTF-8")+"&signature="+URLEncoder.encode(envelope.signature,"UTF-8")+"&rc4_hash__="+URLEncoder.encode(envelope.hash,"UTF-8")+"&data="+URLEncoder.encode(envelope.data,"UTF-8");
   byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);c.setFixedLengthStreamingMode(bytes.length);try(OutputStream out=c.getOutputStream()){out.write(bytes);}
   int code=c.getResponseCode();if(code!=200){
    String detail="";InputStream failure=c.getErrorStream();if(failure!=null)try(InputStream in=failure){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] part=new byte[1024];int n;while((n=in.read(part))!=-1&&out.size()+n<=16384)out.write(part,0,n);String error=new String(out.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);java.util.regex.Matcher m=java.util.regex.Pattern.compile("\"code\"\\s*:\\s*(-?[0-9]{1,10})").matcher(error);if(m.find())detail="（服务码 "+m.group(1)+"）";
     java.util.regex.Matcher message=java.util.regex.Pattern.compile("\"(?:message|msg|description)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\]){1,2048})\"").matcher(error);if(message.find()){
      String safe=message.group(1).replace("\\\"","\"").replace(credential.serviceToken,"[redacted]").replace(credential.security,"[redacted]").replace(credential.cUserId,"[redacted]").replace(credential.userId,"[redacted]");
      safe=safe.replaceAll("(?i)https?[^ ]+","[url]").replaceAll("[A-Za-z0-9_+/=.-]{20,}","[redacted]").replaceAll("[0-9]{10,}","[id]");detail+="："+safe;
     }
    }
    throw new IOException("互联证书服务 HTTP "+code+detail);
   }
   ByteArrayOutputStream result=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(closed)throw new InterruptedIOException("连接已取消");if(result.size()+n>262144)throw new IOException("证书响应过大");result.write(b,0,n);}}
   return new Reply(result.toByteArray(),c.getHeaderFields());
  }finally{c.disconnect();active=null;}
 }
 @Override public void close(){closed=true;HttpsURLConnection c=active;if(c!=null)c.disconnect();cookies.getCookieStore().removeAll();}
}
