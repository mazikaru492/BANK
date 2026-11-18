package com.example.bank;

final class BankException extends RuntimeException {
    final int status;
    BankException(int status, String message) { super(message); this.status = status; }
}
