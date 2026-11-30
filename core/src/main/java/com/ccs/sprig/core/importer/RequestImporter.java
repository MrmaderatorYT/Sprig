package com.ccs.sprig.core.importer;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Offline import only. Shell commands are tokenized, never executed; unsupported options fail closed. */
public final class RequestImporter {
    public static final int MAX_INPUT=2*1024*1024, MAX_REQUEST=1024*1024, MAX_ENTRIES=8;
    public static final class Request {
        public final String url,raw,protocol;
        public Request(String url,String raw){this(url,raw,"AUTO");}
        public Request(String url,String raw,String protocol){this.url=url;this.raw=raw;this.protocol=protocol;}
    }
    private RequestImporter(){}
    public static List<Request> parse(String input)throws IOException {
        if(input==null||input.length()>MAX_INPUT)throw new IOException("Import exceeds 2 MiB text limit");
        int first=0;while(first<input.length()&&Character.isWhitespace(input.charAt(first)))first++;
        if(first<input.length()&&input.charAt(first)=='{')return har(input);
        return List.of(curl(input));
    }
    public static Request curl(String input)throws IOException {
        List<String> args=words(input);if(args.isEmpty()||!args.get(0).equals("curl"))throw new IOException("Expected a curl command or HAR document");
        String url=null,method="GET",body=null,protocol="AUTO";boolean methodSet=false,head=false;List<String> headers=new ArrayList<>();
        for(int i=1;i<args.size();i++){
            String option=args.get(i),value=null;int eq=option.startsWith("--")?option.indexOf('='):-1;
            if(eq>0){value=option.substring(eq+1);option=option.substring(0,eq);}
            switch(option){
                case "-X":case "--request":case "-H":case "--header":case "-d":case "--data":case "--data-raw":case "--data-binary":case "--url":case "-b":case "--cookie":
                    if(value==null){if(++i>=args.size())throw new IOException("Missing value for "+option);value=args.get(i);}
                    if(option.equals("-X")||option.equals("--request")){method=value;methodSet=true;}
                    else if(option.equals("--url")){if(url!=null)throw new IOException("Only one target is allowed");url=value;}
                    else if(option.equals("-H")||option.equals("--header")){if(headers.size()==128)throw new IOException("Too many headers");headers.add(value);}
                    else if(option.equals("-b")||option.equals("--cookie")){if(!value.contains("="))throw new IOException("Cookie files are not supported");headers.add("Cookie: "+value);}
                    else {if(body!=null)throw new IOException("Repeated data options require manual editing");if(value.startsWith("@")&&!option.equals("--data-raw"))throw new IOException("File references are not imported");body=value;}
                    break;
                case "-I":case "--head":head=true;break;
                case "--http1.1":protocol="HTTP/1.1";break;case "--http2":protocol="HTTP/2";break;case "--http3":protocol="HTTP/3";break;case "-s":case "--silent":case "-S":case "--show-error":case "--compressed":break;
                default:if(option.startsWith("-"))throw new IOException("Unsupported curl option: "+option);if(url!=null)throw new IOException("Only one target is allowed");url=option;
            }
        }
        if(!methodSet)method=head?"HEAD":body==null?"GET":"POST";
        Request result=build(url,method,headers,body==null?new byte[0]:body.getBytes(StandardCharsets.UTF_8));return new Request(result.url,result.raw,protocol);
    }
    private static List<String> words(String command)throws IOException{
        if(command==null||command.length()>MAX_INPUT)throw new IOException("Import exceeds 2 MiB text limit");
        List<String> out=new ArrayList<>();StringBuilder word=new StringBuilder();char quote=0;boolean present=false;
        for(int i=0;i<command.length();i++){
            char c=command.charAt(i);if(c==0)throw new IOException("NUL in command");
            if(c=='\\'&&quote!='\''){if(++i>=command.length())throw new IOException("Trailing escape");char next=command.charAt(i);if(next!='\n')word.append(next);present=true;continue;}
            if(quote!=0){if(c==quote)quote=0;else word.append(c);present=true;continue;}
            if(c=='\''||c=='"'){quote=c;present=true;continue;}
            if(Character.isWhitespace(c)){if(present){out.add(word.toString());word.setLength(0);present=false;if(out.size()>512)throw new IOException("Too many command arguments");}continue;}
            if(";|&<>`$".indexOf(c)>=0)throw new IOException("Shell operators/substitution are not supported");word.append(c);present=true;
        }
        if(quote!=0)throw new IOException("Unclosed quote");if(present)out.add(word.toString());return out;
    }
    private static List<Request> har(String input)throws IOException{
        JsonReader r=new JsonReader(new StringReader(input));List<Request> result=new ArrayList<>();
        r.beginObject();while(r.hasNext()){String key=r.nextName();if(key.equals("log")){r.beginObject();while(r.hasNext()){if(r.nextName().equals("entries")){r.beginArray();while(r.hasNext()){if(result.size()==MAX_ENTRIES)throw new IOException("HAR has more than 8 entries; select a smaller export");result.add(entry(r));}r.endArray();}else skip(r,0);}r.endObject();}else skip(r,0);}r.endObject();if(r.peek()!=JsonToken.END_DOCUMENT)throw new IOException("Trailing HAR content");if(result.isEmpty())throw new IOException("HAR contains no requests");return result;
    }
    private static Request entry(JsonReader r)throws IOException{
        Request request=null;boolean truncated=false;r.beginObject();while(r.hasNext()){String key=r.nextName();if(key.equals("request"))request=request(r);else if(key.equals("_truncated"))truncated=r.nextBoolean();else skip(r,0);}r.endObject();if(truncated)throw new IOException("Truncated capture cannot be replayed as a complete request");if(request==null)throw new IOException("HAR entry has no request");return request;
    }
    private static Request request(JsonReader r)throws IOException{
        String url=null,method="GET",text=null,encoding=null;List<String> headers=new ArrayList<>();r.beginObject();while(r.hasNext()){String key=r.nextName();switch(key){case "url":url=r.nextString();break;case "method":method=r.nextString();break;case "headers":r.beginArray();while(r.hasNext()){if(headers.size()==128)throw new IOException("Too many headers");String n=null,v=null;r.beginObject();while(r.hasNext()){String h=r.nextName();if(h.equals("name"))n=r.nextString();else if(h.equals("value"))v=r.nextString();else skip(r,0);}r.endObject();if(n==null||v==null)throw new IOException("Incomplete header");if(!n.startsWith(":"))headers.add(n+": "+v);}r.endArray();break;case "postData":r.beginObject();while(r.hasNext()){String p=r.nextName();if(p.equals("text"))text=r.nextString();else if(p.equals("_encoding")||p.equals("encoding"))encoding=r.nextString();else if(p.equals("params"))throw new IOException("HAR form parameters without exact wire text require manual reconstruction");else skip(r,0);}r.endObject();break;default:skip(r,0);}}r.endObject();
        byte[] body=new byte[0];if(text!=null){try{if(encoding!=null&&!encoding.equals("base64"))throw new IOException("Unsupported HAR body encoding");body="base64".equals(encoding)?Base64.getDecoder().decode(text):text.getBytes(StandardCharsets.UTF_8);}catch(IllegalArgumentException e){throw new IOException("Invalid Base64 body",e);}}
        return build(url,method,headers,body);
    }
    private static void skip(JsonReader r,int depth)throws IOException{
        if(depth>32)throw new IOException("HAR nesting exceeds 32 levels");if(r.peek()==JsonToken.BEGIN_OBJECT){r.beginObject();while(r.hasNext()){r.nextName();skip(r,depth+1);}r.endObject();}else if(r.peek()==JsonToken.BEGIN_ARRAY){r.beginArray();while(r.hasNext())skip(r,depth+1);r.endArray();}else r.skipValue();
    }
    private static Request build(String url,String method,List<String> headers,byte[] body)throws IOException{
        URI uri;try{uri=URI.create(url);}catch(Exception e){throw new IOException("Invalid target URL",e);}
        if(!("http".equalsIgnoreCase(uri.getScheme())||"https".equalsIgnoreCase(uri.getScheme()))||uri.getHost()==null||uri.getUserInfo()!=null||uri.getFragment()!=null||uri.getPort()>65535)throw new IOException("Use an HTTP(S) URL without embedded credentials or fragment");
        if(!method.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,32}"))throw new IOException("Invalid method");
        String path=uri.getRawPath();if(path==null||path.isEmpty())path="/";if(uri.getRawQuery()!=null)path+='?'+uri.getRawQuery();String host=uri.getRawAuthority();
        StringBuilder raw=new StringBuilder(method+" "+path+" HTTP/1.1\r\nHost: "+host+"\r\n");boolean contentType=false;
        for(String header:headers){int colon=header.indexOf(':');if(colon<=0||header.indexOf('\r')>=0||header.indexOf('\n')>=0||header.indexOf(0)>=0||!header.substring(0,colon).matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"))throw new IOException("Invalid header");String name=header.substring(0,colon);if(name.equalsIgnoreCase("Host")||name.equalsIgnoreCase("Content-Length")||name.equalsIgnoreCase("Transfer-Encoding")||name.equalsIgnoreCase("Connection"))continue;if(name.equalsIgnoreCase("Content-Type"))contentType=true;raw.append(header).append("\r\n");}
        if(body.length>0&&!contentType)raw.append("Content-Type: application/x-www-form-urlencoded\r\n");raw.append("Connection: close\r\n");if(body.length>0)raw.append("Content-Length: ").append(body.length).append("\r\n");raw.append("\r\n");if(raw.length()+body.length>MAX_REQUEST)throw new IOException("Imported request exceeds 1 MiB");raw.append(new String(body,StandardCharsets.ISO_8859_1));return new Request(url,raw.toString());
    }
}
