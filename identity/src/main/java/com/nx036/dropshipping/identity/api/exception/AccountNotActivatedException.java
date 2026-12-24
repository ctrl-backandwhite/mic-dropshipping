package com.nx036.dropshipping.identity.api.exception;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import org.springframework.security.core.AuthenticationException;

/**
 * Acceso con la contraseña CORRECTA a una cuenta que aún no se ha activado (17-dic-2026).
 *
 * <p>Se dice el motivo porque solo se llega aquí con la contraseña buena: quien la sabe ya es el dueño, y no se
 * abre ningún oráculo de enumeración. Con el 401 genérico, quien cerraba la app antes de teclear el código no tenía
 * forma de volver a la pantalla de activación: el acceso le decía «credenciales incorrectas» y nada más.
 */
public class AccountNotActivatedException extends AuthenticationException {

    public AccountNotActivatedException() {
        super(ErrorCode.ACCOUNT_NOT_ACTIVATED.name());
    }
}
