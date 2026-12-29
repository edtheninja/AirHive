package com.airhive.backend.exception;

/** A flight number or aircraft time slot is already in use. */
public final class FlightCreationConflictException extends DuplicateResourceException {

    public FlightCreationConflictException(String message) {
        super(message);
    }
}
