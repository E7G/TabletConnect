// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
import local.tabletshare.account.*;
import java.io.*;
import java.util.Base64;

public final class AccountSmoke {
 interface Action {void run()throws Exception;}
 static void reject(Action action)throws Exception{try{action.run();throw new AssertionError("Accepted invalid input");}catch(IOException|IllegalArgumentException expected){}}
 public static void main(String[] args)throws Exception{
  AccountHttp.checked("https://account.xiaomi.com/longPolling/loginUrl",false);
  AccountHttp.checked("https://ak.lp.account.xiaomi.com/lp/s",false);
  AccountHttp.checked("https://sts-idm.api.io.mi.com/sts",true);
  for(String url:new String[]{"http://account.xiaomi.com/a","https://account.xiaomi.com.evil.example/a","https://evilaccount.xiaomi.com/a","https://account.xiaomi.com@evil.example/a","https://user@account.xiaomi.com/a","https://account.xiaomi.com:444/a","file:///etc/passwd","https://account.xiaomi.com/a#x","https://127.0.0.1/"})reject(()->AccountHttp.checked(url,true));
  reject(()->AccountHttp.checked("https://sts-idm.api.io.mi.com/sts",false));
  try(AccountHttp http=new AccountHttp()){
   String id="android_11111111-2222-4333-8444-555555555555";http.setPassportDevice(id);
   if(!id.equals(http.cookie("https://account.xiaomi.com/longPolling/loginUrl","deviceId")))throw new AssertionError("Missing login device cookie");
   if(!id.equals(http.cookie("https://ak.lp.account.xiaomi.com/lp/s","deviceId")))throw new AssertionError("Missing polling device cookie");
   if(!id.equals(http.cookie("https://sts-idm.api.io.mi.com/sts","deviceId")))throw new AssertionError("Missing device binding during STS exchange");
   java.lang.reflect.Field jar=AccountHttp.class.getDeclaredField("cookies");jar.setAccessible(true);
   java.net.CookieManager cookies=(java.net.CookieManager)jar.get(http);
   for(String host:new String[]{"idm.api.io.mi.com","other.io.mi.com","sts-idm.api.io.mi.com.evil.example"}){
    if(!cookies.get(java.net.URI.create("https://"+host+"/"),java.util.Collections.emptyMap()).getOrDefault("Cookie",java.util.Collections.emptyList()).isEmpty())throw new AssertionError("Device cookie escaped explicit login hosts");
   }
   reject(()->http.setPassportDevice("android_bad; injected=1"));
  }
  try(AccountHttp http=new AccountHttp()){http.close();reject(()->http.get("https://account.xiaomi.com/",false,1000,10));}
  String security=Base64.getEncoder().encodeToString(new byte[32]);
  MiCredential value=new MiCredential("123456789","encrypted-user","service-secret",security);
  if(value.toString().contains("service-secret")||!value.maskedUser().equals("****6789"))throw new AssertionError("Credential disclosure");
  reject(()->new MiCredential("123","user","token\r\nHeader: value",security));
  reject(()->new MiCredential("123","user","token;other=value",security));
  reject(()->new MiCredential("123","user","token","broken"));
  reject(()->new MiCredential("123","user","",security));
  System.out.println("PASS: account HTTPS scope, hostile URL rejection, cancellation, credential validation and redaction");
 }
}
