/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2026 Cloudempiere                                            *
 * This program is free software; you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program; if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 *****************************************************************************/
package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.osgi.framework.FrameworkUtil;

import com.cloudempiere.ai.mcp.McpRequestHandler;
import com.cloudempiere.ai.mcp.McpServlet;
import com.cloudempiere.ai.mcp.McpToolCatalog;
import com.cloudempiere.ai.test.categories.UnitTest;

import dev.langchain4j.agent.tool.Tool;

/**
 * CLD-3134: the /ai-mcp servlet itself, driven through {@code HttpServlet.service} as the web container calls it:
 * method dispatch, how the request reaches the handler, and how the handler's reply is written back. The checks
 * behind the reply are {@link McpRequestHandlerTest}'s.
 */
@UnitTest
public class McpServletTest {

    private static final String TOKEN = "Bearer good-token";
    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
        + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}";

    public static class Tools {
        @Tool("Greet in Slovak")
        public String greet() {
            return "Dobrý deň, Žilina";
        }
    }

    /** Accepts {@link #TOKEN}; records the address the servlet passed on. */
    private static final class FakeEnvironment implements McpRequestHandler.Environment {
        String seenRemoteIp;
        String seenRemoteHost;

        @Override
        public Properties authenticate(String authorizationHeader, String remoteIp, String remoteHost) {
            seenRemoteIp = remoteIp;
            seenRemoteHost = remoteHost;
            if (!TOKEN.equals(authorizationHeader)) {
                throw new SecurityException("Token is revoked");
            }
            Properties ctx = new Properties();
            ctx.setProperty("#AD_Client_ID", "11");
            ctx.setProperty("#AD_Role_ID", "103");
            ctx.setProperty("#AD_User_ID", "101");
            return ctx;
        }

        @Override
        public boolean isEnabled(Properties ctx) {
            return true;
        }

        @Override
        public String allowedOrigins() {
            return "";
        }

        @Override
        public int maxRequestBytes(Properties ctx) {
            return 100_000;
        }

        @Override
        public int maxEmbeddedKb(Properties ctx) {
            return 2048;
        }

        @Override
        public McpToolCatalog catalog(Properties ctx) {
            return McpToolCatalog.of(new Tools());
        }

        @Override
        public void bind(Properties ctx) {
            // no ServerContext outside the server
        }

        @Override
        public void unbind() {
            // nothing bound
        }
    }

    /** The servlet with a fake server behind it. */
    private static final class TestServlet extends McpServlet {
        private static final long serialVersionUID = 1L;
        final FakeEnvironment environment = new FakeEnvironment();

        @Override
        protected McpRequestHandler.Environment createEnvironment() {
            return environment;
        }
    }

    /** What the servlet wrote. */
    private static final class Written {
        int status = 200;
        String contentType;
        String characterEncoding;
        final Map<String, String> headers = new LinkedHashMap<>();
        final StringWriter body = new StringWriter();
    }

    private static HttpServletRequest request(String method, String body, Map<String, String> headers) {
        String[] encoding = { null };
        return (HttpServletRequest) Proxy.newProxyInstance(McpServletTest.class.getClassLoader(),
            new Class<?>[] { HttpServletRequest.class }, (proxy, m, args) -> {
                switch (m.getName()) {
                    case "getMethod":
                        return method;
                    case "getProtocol":
                        return "HTTP/1.1";
                    case "getHeader":
                        return headers.get((String) args[0]);
                    case "getDateHeader":
                        return -1L;
                    case "getRemoteAddr":
                        return "10.0.0.7";
                    case "getRemoteHost":
                        return "client.example";
                    case "getContentLength":
                        return body == null ? -1 : body.getBytes(StandardCharsets.UTF_8).length;
                    case "getCharacterEncoding":
                        return encoding[0];
                    case "setCharacterEncoding":
                        encoding[0] = (String) args[0];
                        return null;
                    case "getReader":
                        return new BufferedReader(new StringReader(body == null ? "" : body));
                    default:
                        throw new UnsupportedOperationException("request." + m.getName());
                }
            });
    }

    private static HttpServletResponse response(Written written) {
        PrintWriter writer = new PrintWriter(written.body);
        return (HttpServletResponse) Proxy.newProxyInstance(McpServletTest.class.getClassLoader(),
            new Class<?>[] { HttpServletResponse.class }, (proxy, m, args) -> {
                switch (m.getName()) {
                    case "setStatus":
                        written.status = (Integer) args[0];
                        return null;
                    case "setHeader":
                        written.headers.put((String) args[0], (String) args[1]);
                        return null;
                    case "setContentType":
                        written.contentType = (String) args[0];
                        return null;
                    case "setCharacterEncoding":
                        written.characterEncoding = (String) args[0];
                        return null;
                    case "getWriter":
                        return writer;
                    default:
                        throw new UnsupportedOperationException("response." + m.getName());
                }
            });
    }

    private static Written call(McpServlet servlet, String method, String body, Map<String, String> headers)
        throws Exception {
        Written written = new Written();
        servlet.service(request(method, body, headers), response(written));
        return written;
    }

    private static TestServlet started() {
        TestServlet servlet = new TestServlet();
        servlet.init();
        return servlet;
    }

    @Test
    void getIsNotAllowed() throws Exception {
        Written written = call(started(), "GET", null, Map.of());

        assertThat(written.status).isEqualTo(405);
        assertThat(written.headers).containsEntry("Allow", "POST");
        assertThat(written.body.toString()).isEqualTo("Use POST");
    }

    @Test
    void deleteIsNotAllowed() throws Exception {
        Written written = call(started(), "DELETE", null, Map.of());

        assertThat(written.status).isEqualTo(405);
        assertThat(written.headers).containsEntry("Allow", "POST");
        assertThat(written.body.toString()).isEqualTo("No sessions");
    }

    @Test
    void postWithoutTokenAsksForOne() throws Exception {
        Written written = call(started(), "POST", INITIALIZE, Map.of("Content-Type", "application/json"));

        assertThat(written.status).isEqualTo(401);
        assertThat(written.headers).containsEntry("WWW-Authenticate", McpRequestHandler.WWW_AUTHENTICATE);
        assertThat(written.body.toString()).isEqualTo("Authentication required");
    }

    @Test
    void postWritesTheHandlersJsonReplyAsUtf8() throws Exception {
        TestServlet servlet = started();
        Written written = call(servlet, "POST", INITIALIZE, Map.of("Authorization", TOKEN));

        assertThat(written.status).isEqualTo(200);
        assertThat(written.contentType).isEqualTo("application/json");
        assertThat(written.characterEncoding).isEqualTo("UTF-8");
        JSONObject reply = new JSONObject(written.body.toString());
        assertThat(reply.getJSONObject("result").getString("protocolVersion")).isEqualTo("2025-06-18");
        // "dev" on a plain JVM, the bundle version when Tycho runs the test inside OSGi
        assertThat(reply.getJSONObject("result").getJSONObject("serverInfo").getString("version")).isNotEmpty();
        assertThat(servlet.environment.seenRemoteIp).isEqualTo("10.0.0.7");
        assertThat(servlet.environment.seenRemoteHost).isEqualTo("client.example");
    }

    @Test
    void toolResultKeepsNonAsciiText() throws Exception {
        String call = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"greet\",\"arguments\":{}}}";
        Written written = call(started(), "POST", call, Map.of("Authorization", TOKEN));

        assertThat(written.status).isEqualTo(200);
        assertThat(written.body.toString()).contains("Dobrý deň, Žilina");
    }

    @Test
    void forwardedAddressIsPassedOn() throws Exception {
        TestServlet servlet = started();
        call(servlet, "POST", INITIALIZE, Map.of("Authorization", TOKEN, "X-Forwarded-For", "203.0.113.9"));

        assertThat(servlet.environment.seenRemoteIp).isEqualTo("203.0.113.9");
    }

    @Test
    void notificationGetsAcceptedWithoutBody() throws Exception {
        String notification = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
        Written written = call(started(), "POST", notification, Map.of("Authorization", TOKEN));

        assertThat(written.status).isEqualTo(202);
        assertThat(written.contentType).isNull();
        assertThat(written.body.toString()).isEmpty();
    }

    @Test
    void withoutOsgiEveryTokenIsRefused() throws Exception {
        // the real servlet outside the server: no token service to ask, so no request gets through
        assumeTrue(FrameworkUtil.getBundle(McpServlet.class) == null, "only on a plain JVM, not inside OSGi");
        McpServlet servlet = new McpServlet();
        servlet.init();
        Written written = call(servlet, "POST", INITIALIZE, Map.of("Authorization", TOKEN));
        servlet.destroy();

        assertThat(written.status).isEqualTo(401);
        assertThat(written.headers).containsEntry("WWW-Authenticate", McpRequestHandler.WWW_AUTHENTICATE);
    }
}
