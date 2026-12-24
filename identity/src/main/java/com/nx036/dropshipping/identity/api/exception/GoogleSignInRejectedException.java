package com.nx036.dropshipping.identity.api.exception;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import org.springframework.security.core.AuthenticationException;

/**
 * El acceso con Google de la app móvil no se concede, y el motivo SÍ se dice.
 *
 * <p>A diferencia del 401 genérico del acceso por contraseña, aquí el motivo no abre ningún oráculo de
 * enumeración: solo se llega a él con un token que Google ha firmado para esa persona, que ya ha demostrado
 * ser la dueña del correo. Callarlo dejaría a la app contestando «inténtalo de nuevo» a algo que reintentar
 * no arregla, como el segundo factor o una cuenta por vincular.
 *
 * <p>El código es una constante de {@link ErrorCode}, que trae el texto en los ocho idiomas.
 */
public class GoogleSignInRejectedException extends AuthenticationException {

    private final ErrorCode codigo;

    public GoogleSignInRejectedException(ErrorCode codeText) {
        super(codeText.name());
        this.codigo = codeText;
    }

    public ErrorCode getCodigo() {
        return codigo;
    }
}
