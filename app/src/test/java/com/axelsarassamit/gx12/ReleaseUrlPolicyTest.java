package com.axelsarassamit.gx12;
import org.junit.Test;
import static org.junit.Assert.*;
public class ReleaseUrlPolicyTest {
    @Test public void acceptsExpectedReleaseAndGithubAssetHosts()throws Exception{
        assertEquals("api.github.com",ReleaseUrlPolicy.validate("https://api.github.com/repos/axelsarassamit/RideDeck/releases/latest","axelsarassamit/RideDeck").getHost());
        assertEquals("github.com",ReleaseUrlPolicy.validate("https://github.com/axelsarassamit/RideDeck/releases/download/v0.12.32/checksums.txt","axelsarassamit/RideDeck").getHost());
        assertEquals("release-assets.githubusercontent.com",ReleaseUrlPolicy.validate("https://release-assets.githubusercontent.com/assets/a","axelsarassamit/RideDeck").getHost());
    }
    @Test public void rejectsUnexpectedSchemeAuthorityHostAndPath()throws Exception{
        for(String url:new String[]{"http://api.github.com/repos/axelsarassamit/RideDeck/releases/latest","https://api.github.com.evil.test/repos/axelsarassamit/RideDeck/releases/latest","https://api.github.com@evil.test/repos/axelsarassamit/RideDeck/releases/latest","https://github.com:444/axelsarassamit/RideDeck/releases/download/v1/a.apk","https://github.com/other/repo/releases/download/v1/a.apk","https://evil.test/a"}){
            try{ReleaseUrlPolicy.validate(url,"axelsarassamit/RideDeck");fail(url);}catch(SecurityException expected){}
        }
    }
}
