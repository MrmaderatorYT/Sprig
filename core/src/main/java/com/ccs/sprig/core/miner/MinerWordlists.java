package com.ccs.sprig.core.miner;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Compact built-in name lists for hidden-input discovery. Written for Sprig; extend them with your own words. */
public final class MinerWordlists {
    private MinerWordlists() { }

    public static final List<String> HEADERS = list(
            "x-forwarded-host x-forwarded-for x-forwarded-proto x-forwarded-scheme x-forwarded-port x-forwarded-server x-forwarded-prefix "
            + "x-forwarded-path x-forwarded-uri x-forwarded-ssl x-forwarded-by x-forwarded forwarded x-host x-http-host-override x-original-host "
            + "x-original-url x-rewrite-url x-override-url x-original-uri x-request-uri x-http-method-override x-http-method x-method-override "
            + "x-real-ip x-client-ip x-remote-ip x-remote-addr x-originating-ip x-cluster-client-ip true-client-ip cf-connecting-ip fastly-client-ip "
            + "client-ip via x-via x-wap-profile x-att-deviceid x-requested-with x-request-id x-correlation-id x-trace-id x-amzn-trace-id traceparent "
            + "x-api-key x-api-version x-auth-token x-csrf-token x-xsrf-token x-user x-user-id x-username x-role x-admin x-debug x-debug-mode "
            + "x-test x-backend x-backend-host x-upstream x-proxy-url x-custom-ip-authorization x-azure-ref x-cache-key x-cache x-pwnage "
            + "origin referer user-agent accept accept-language accept-encoding accept-charset range if-none-match if-modified-since if-match "
            + "if-range pragma cache-control max-forwards from dnt upgrade-insecure-requests save-data device-memory dpr viewport-width width "
            + "x-ua-compatible x-frame-options x-content-type-options front-end-https x-url-scheme x-scheme x-https x-ssl x-secure "
            + "cf-ipcountry cf-visitor cf-ray x-country-code x-geo-country x-timer x-served-by x-varnish surrogate-capability surrogate-key "
            + "x-akamai-edgescape akamai-origin-hop x-edge-location x-device x-device-type x-mobile x-ucbrowser-ua x-operamini-phone-ua "
            + "x-middleton-response x-original-method x-tenant x-tenant-id x-org-id x-account-id x-client-id x-session-id x-token x-access-token "
            + "x-authorization x-proxy-authorization proxy x-proxy-user-ip x-source-ip x-true-ip x-server-name x-server-port x-http-destinationurl "
            + "destination x-wp-nonce x-shopify-topic x-github-event x-gitlab-event x-hub-signature x-locale x-language x-timezone x-version "
            + "x-app-version x-platform x-environment x-env x-feature x-features x-flags x-preview x-internal x-bypass x-override x-callback x-redirect");

    public static final List<String> PARAMETERS = list(
            "id user username name email password pass token key api_key apikey auth access_token session sid csrf debug test admin role "
            + "redirect redirect_uri redirect_url return return_url returnurl returnto next url uri link dest destination continue callback jsonp cb "
            + "q query search s keyword keywords term filter sort order orderby sortby dir direction page p per_page limit offset start count size "
            + "lang language locale country region currency format type output view mode action cmd command exec method do op func function "
            + "file filename path dir folder doc document template tpl include inc load read download upload image img src source data content "
            + "body text message msg comment title subject description category cat tag tags ref referrer origin utm_source utm_medium utm_campaign "
            + "utm_content utm_term fbclid gclid from to date time year month day begin end price amount quantity qty product item code coupon "
            + "discount promo order account profile uid userid user_id pid cid gid tid ids group groups scope state nonce client_id client_secret "
            + "response_type grant_type code_challenge hash sig signature version v api host domain site port proxy target preview draft "
            + "enabled disabled active status flag feature env config settings option options fields include_fields exclude expand embed "
            + "showall show hide verbose trace source_map raw json xml html pretty callbackurl webhook email_address phone address zip "
            + "first_name last_name firstname lastname fullname nickname display_name avatar theme style skin layout width height x y lat lng "
            + "geo ip device os browser app app_id appid store shop cart checkout payment card back prev step wizard tab section anchor "
            + "isadmin is_admin superuser staff internal impersonate sudo bypass override force confirm approved verified");

    private static List<String> list(String words) { return Collections.unmodifiableList(Arrays.asList(words.split(" "))); }
}
