package com.checkout.backend.user.controller;

import com.checkout.backend.exceptions.UnauthenticatedException;
import com.checkout.backend.security.RateLimiter;
import com.checkout.backend.security.RefreshCookie;
import com.checkout.backend.user.dto.AuthResponse;
import com.checkout.backend.user.dto.GoogleLoginRequest;
import com.checkout.backend.user.dto.LoginRequest;
import com.checkout.backend.user.dto.RefreshTokenRequest;
import com.checkout.backend.user.dto.RegisterUserRequest;
import com.checkout.backend.user.dto.ResendVerificationRequest;
import com.checkout.backend.user.dto.VerifyEmailRequest;
import com.checkout.backend.user.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Entrada y salida de la aplicacion.
 *
 * Es el unico controller con rutas publicas, declaradas en SecurityConfig. Son
 * las que un usuario sin sesion necesita para conseguir una; todo lo demas exige
 * token.
 *
 * /auth no nombra un recurso sino una accion, y eso se aparta de la convencion
 * que sigue el resto de la API. Es deliberado: iniciar sesion no crea ni
 * modifica una entidad, y forzarlo a parecer un recurso — POST /sessions —
 * describiria peor lo que pasa de lo que ayudaria la coherencia.
 *
 * El token de refresco sale en el cuerpo o, si el cliente manda
 * X-Session-Mode: cookie, en una cookie HttpOnly (ver RefreshCookie). Refresh y
 * logout lo aceptan de las dos formas.
 */
@RestController
@RequestMapping("/auth")
public class AuthController {

    /**
     * Limites de ritmo de las puertas que se pueden forzar probando.
     *
     * Son holgados a proposito: tienen que estorbar a quien prueba contrasenas en
     * serie, no a una persona que se equivoco tres veces ni a un salon entero. Toda
     * la red de la universidad sale a internet por la misma direccion, asi que los
     * limites por direccion tienen que aguantar a una clase completa registrandose
     * o entrando a la vez (la exposicion, por ejemplo). Lo que de verdad frena la
     * fuerza bruta es el limite por correo; y lo que protege los creditos de
     * Anthropic es el tope del dia de AiQuota, no el registro.
     */
    private static final Duration WINDOW = Duration.ofMinutes(5);
    static final int LOGIN_PER_EMAIL = 10;
    static final int LOGIN_PER_IP = 150;
    static final int GOOGLE_PER_IP = 100;
    private static final Duration SLOW_WINDOW = Duration.ofHours(1);
    public static final int REGISTER_PER_IP = 60;
    static final int RESEND_PER_IP = 30;
    /** Como el login por direccion: un salon entero puede tener 2FA y entrar a la vez. */
    static final int TWO_FACTOR_PER_IP = 150;
    private static final String TOO_MANY = "Demasiados intentos. Espera unos minutos y vuelve a intentarlo.";

    private final AuthService authService;
    private final RefreshCookie refreshCookie;
    private final RateLimiter rateLimiter;

    public AuthController(AuthService authService, RefreshCookie refreshCookie, RateLimiter rateLimiter) {
        this.authService = authService;
        this.refreshCookie = refreshCookie;
        this.rateLimiter = rateLimiter;
    }

    /**
     * POST /api/v1/auth/register
     *
     * 201 porque crea un usuario. No lleva Location: el recurso creado solo es
     * accesible en /users/me, que no depende de un id. Si hay que verificar el
     * correo, el cuerpo trae al usuario sin tokens.
     */
    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterUserRequest request,
                                                 HttpServletRequest http) {
        // Cada cuenta nueva estrena fichas y cupo de IA, asi que crearlas en serie
        // sale gratis para quien lo hace y caro para los creditos de Anthropic.
        rateLimiter.check("register:" + RateLimiter.clientIp(http), REGISTER_PER_IP, SLOW_WINDOW,
                "Se crearon varias cuentas desde esta red. Intenta de nuevo en un rato.");
        return respond(HttpStatus.CREATED, authService.register(request), http);
    }

    /**
     * POST /api/v1/auth/login
     *
     * 200 y no 201: no crea nada del lado del servidor. La sesion vive en el
     * token que se lleva el cliente. 403 si la cuenta no verifico su correo.
     */
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        String email = request.getEmail() == null ? "" : request.getEmail().strip().toLowerCase(Locale.ROOT);
        rateLimiter.check("login:" + email, LOGIN_PER_EMAIL, WINDOW, TOO_MANY);
        rateLimiter.check("login-ip:" + RateLimiter.clientIp(http), LOGIN_PER_IP, WINDOW, TOO_MANY);
        return respond(HttpStatus.OK, authService.login(request), http);
    }

    /**
     * POST /api/v1/auth/google
     *
     * "Continuar con Google": recibe el ID token de Google, entra o crea la
     * cuenta, y responde con los mismos tokens que el login.
     */
    @PostMapping("/google")
    public ResponseEntity<AuthResponse> google(@Valid @RequestBody GoogleLoginRequest request,
                                               HttpServletRequest http) {
        // El ID token no se puede adivinar, pero cada intento verifica una firma y,
        // si es nuevo, crea una cuenta entera: tambien conviene un techo.
        rateLimiter.check("google:" + RateLimiter.clientIp(http), GOOGLE_PER_IP, WINDOW, TOO_MANY);
        return respond(HttpStatus.OK, authService.loginWithGoogle(request.getCredential()), http);
    }

    /** POST /api/v1/auth/refresh: con el token en el cuerpo (movil) o en la cookie (web). */
    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(@Valid @RequestBody(required = false) RefreshTokenRequest request,
                                                @CookieValue(name = RefreshCookie.NAME, required = false) String cookie,
                                                HttpServletRequest http) {
        String token = presented(request, cookie);
        if (token == null) {
            throw new UnauthenticatedException("No hay una sesión activa.");
        }
        return respond(HttpStatus.OK, authService.refresh(token), http);
    }

    /**
     * POST /api/v1/auth/logout
     *
     * 204 sin cuerpo. Responde igual aunque el token no exista: decir lo
     * contrario permitiria averiguar que tokens son validos sin tener ninguno.
     * Siempre borra la cookie.
     */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@Valid @RequestBody(required = false) RefreshTokenRequest request,
                                       @CookieValue(name = RefreshCookie.NAME, required = false) String cookie) {
        String token = presented(request, cookie);
        if (token != null) {
            authService.logout(token);
        }
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, refreshCookie.clear().toString()).build();
    }

    /**
     * POST /api/v1/auth/2fa/verify: el segundo paso del inicio de sesion. Recibe el
     * desafio que devolvio el primero y el codigo de la app autenticadora (o uno de
     * recuperacion), y recien entonces entrega los tokens.
     *
     * Cada desafio admite cinco intentos; ademas hay un techo por direccion para
     * que no se puedan pedir desafios en serie y probar codigos con cada uno.
     */
    @PostMapping("/2fa/verify")
    public ResponseEntity<AuthResponse> verifyTwoFactor(@Valid @RequestBody TwoFactorVerifyRequest request,
                                                        HttpServletRequest http) {
        rateLimiter.check("2fa-ip:" + RateLimiter.clientIp(http), TWO_FACTOR_PER_IP, WINDOW, TOO_MANY);
        return respond(HttpStatus.OK, authService.completeTwoFactor(request.challenge(), request.code()), http);
    }

    public record TwoFactorVerifyRequest(
            @jakarta.validation.constraints.NotBlank(message = "Falta el desafío del inicio de sesión.") String challenge,
            @jakarta.validation.constraints.NotBlank(message = "Escribe el código de tu app autenticadora.") String code) {
    }

    /** POST /api/v1/auth/verify-email: el enlace del correo. Verifica y deja la sesion abierta. */
    @PostMapping("/verify-email")
    public ResponseEntity<AuthResponse> verifyEmail(@Valid @RequestBody VerifyEmailRequest request,
                                                    HttpServletRequest http) {
        return respond(HttpStatus.OK, authService.verifyEmail(request.token()), http);
    }

    /**
     * POST /api/v1/auth/resend-verification
     *
     * 202 siempre, exista o no la cuenta: si no, serviria para averiguar que
     * correos estan registrados.
     */
    @PostMapping("/resend-verification")
    public ResponseEntity<Void> resendVerification(@Valid @RequestBody ResendVerificationRequest request,
                                                   HttpServletRequest http) {
        // Sin techo, esta ruta publica sirve para llenar de correos la bandeja de
        // cualquiera cuya direccion alguien conozca.
        rateLimiter.check("resend:" + RateLimiter.clientIp(http), RESEND_PER_IP, SLOW_WINDOW,
                "Pediste varios correos de confirmación. Revisa tu bandeja y espera unos minutos.");
        authService.resendVerification(request.email());
        return ResponseEntity.accepted().build();
    }

    private static String presented(RefreshTokenRequest body, String cookie) {
        String token = body != null && body.getRefreshToken() != null ? body.getRefreshToken() : cookie;
        return token == null || token.isBlank() ? null : token;
    }

    /** Si la web pidio cookie, el token de refresco sale de la respuesta y va a la cookie. */
    private ResponseEntity<AuthResponse> respond(HttpStatus status, AuthResponse auth, HttpServletRequest http) {
        if (!RefreshCookie.requested(http) || auth.getRefreshToken() == null) {
            return ResponseEntity.status(status).body(auth);
        }
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, refreshCookie.issue(auth.getRefreshToken()).toString())
                .body(auth.toBuilder().refreshToken(null).build());
    }

}
