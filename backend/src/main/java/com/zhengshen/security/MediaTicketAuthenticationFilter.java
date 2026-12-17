package com.zhengshen.security;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.common.api.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class MediaTicketAuthenticationFilter extends OncePerRequestFilter {

    public static final String REQUEST_ATTR_MEDIA_TICKET = "ZHENGSHEN_MEDIA_TICKET";
    private static final Pattern MEDIA_PATH_PATTERN =
            Pattern.compile("^/api/v1/media/(\\d+)(?:/keyframes/\\d+)?$");

    private final MediaTicketProvider mediaTicketProvider;
    private final JsonMapper jsonMapper;

    public MediaTicketAuthenticationFilter(MediaTicketProvider mediaTicketProvider, JsonMapper jsonMapper) {
        this.mediaTicketProvider = mediaTicketProvider;
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String ticket = request.getParameter("ticket");
        Matcher matcher = MEDIA_PATH_PATTERN.matcher(request.getRequestURI());
        if (ticket == null || ticket.isBlank() || !matcher.matches()) {
            filterChain.doFilter(request, response);
            return;
        }

        Optional<MediaTicketProvider.TicketPayload> verified = mediaTicketProvider.verifyTicket(ticket);
        if (verified.isEmpty()) {
            writeErrorResponse(response, ErrorCode.UNAUTHORIZED, "媒体访问票据无效或已过期");
            return;
        }

        long pathMediaId;
        try {
            pathMediaId = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException ex) {
            writeErrorResponse(response, ErrorCode.BAD_REQUEST, "媒体编号格式非法");
            return;
        }

        MediaTicketProvider.TicketPayload payload = verified.get();
        if (payload.mediaId() != pathMediaId) {
            writeErrorResponse(response, ErrorCode.FORBIDDEN, "媒体访问票据与目标资源不匹配");
            return;
        }

        AuthenticatedUser principal = new AuthenticatedUser(
                payload.userId(),
                "ticket-" + payload.userId(),
                "",
                null,
                payload.role()
        );
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                principal,
                null,
                List.of(new SimpleGrantedAuthority(payload.role().name()))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        request.setAttribute(REQUEST_ATTR_MEDIA_TICKET, payload);
        filterChain.doFilter(request, response);
    }

    private void writeErrorResponse(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(code.getHttpStatus().value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(jsonMapper.writeValueAsString(ApiResponse.fail(code, message)));
    }
}
