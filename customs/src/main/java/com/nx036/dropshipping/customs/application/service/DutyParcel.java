package com.nx036.dropshipping.customs.application.service;

/** Un bulto ya formado: lo que declara y cuántas partidas arancelarias distintas contiene. */
public record DutyParcel(int valueCents, int tariffLines) {
}
