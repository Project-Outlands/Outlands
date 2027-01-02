package org.lwjgl.input;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.sdl.SDLKeycode.SDLK_1;
import static org.lwjgl.sdl.SDLKeycode.SDLK_A;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_0;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_1;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_7;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_9;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_COMMA;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_DECIMAL;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_DIVIDE;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_ENTER;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_EQUALS;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_MINUS;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_MULTIPLY;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_PERIOD;
import static org.lwjgl.sdl.SDLKeycode.SDLK_KP_PLUS;
import static org.lwjgl.sdl.SDLKeycode.SDLK_PERIOD;
import static org.lwjgl.sdl.SDLKeycode.SDLK_RETURN;
import static org.lwjgl.sdl.SDLKeycode.SDL_KMOD_NONE;
import static org.lwjgl.sdl.SDLKeycode.SDL_KMOD_NUM;
import static org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_KP_COMMA;
import static org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_KP_DECIMAL;
import static org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_KP_PERIOD;
import static org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_PERIOD;
import static org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_UNKNOWN;

class KeyCodesTest {
    @Test
    void numpadDigitsProduceCharactersOnlyWithNumLock() {
        assertEquals('7', KeyCodes.characterFromSdlKeycode(SDLK_KP_7, SDL_KMOD_NUM));
        assertEquals('1', KeyCodes.characterFromSdlKeycode(SDLK_KP_1, SDL_KMOD_NUM));
        assertEquals('9', KeyCodes.characterFromSdlKeycode(SDLK_KP_9, SDL_KMOD_NUM));
        assertEquals('0', KeyCodes.characterFromSdlKeycode(SDLK_KP_0, SDL_KMOD_NUM));
        assertEquals('.', KeyCodes.characterFromSdlKeycode(SDLK_KP_DECIMAL, SDL_KMOD_NUM));
        assertEquals('.', KeyCodes.characterFromSdlKeycode(SDLK_KP_PERIOD, SDL_KMOD_NUM));

        assertEquals('\0', KeyCodes.characterFromSdlKeycode(SDLK_KP_7, SDL_KMOD_NONE));
        assertEquals('\0', KeyCodes.characterFromSdlKeycode(SDLK_KP_0, SDL_KMOD_NONE));
        assertEquals('\0', KeyCodes.characterFromSdlKeycode(SDLK_KP_DECIMAL, SDL_KMOD_NONE));
        assertEquals('\0', KeyCodes.characterFromSdlKeycode(SDLK_KP_PERIOD, SDL_KMOD_NONE));
    }

    @Test
    void eitherNameOfTheKeypadPeriodIsTheDecimalKey() {
        assertEquals(Keyboard.KEY_DECIMAL, KeyCodes.sdlKeycodeToLwjgl(SDLK_KP_PERIOD));
        assertEquals(Keyboard.KEY_DECIMAL, KeyCodes.sdlKeycodeToLwjgl(SDLK_KP_DECIMAL));
        assertEquals(Keyboard.KEY_DECIMAL, KeyCodes.sdlScancodeToLwjgl(SDL_SCANCODE_KP_PERIOD));
        assertEquals(Keyboard.KEY_DECIMAL, KeyCodes.sdlScancodeToLwjgl(SDL_SCANCODE_KP_DECIMAL));
    }

    @Test
    void theReverseMappingsAnswerWithTheStandardKeypadPeriod() {
        assertEquals(SDL_SCANCODE_KP_PERIOD, KeyCodes.lwjglToSdlScancode(Keyboard.KEY_DECIMAL));
        assertEquals(SDLK_KP_PERIOD, KeyCodes.lwjglToSdlKeycode(Keyboard.KEY_DECIMAL));
        assertEquals(SDL_SCANCODE_KP_DECIMAL, KeyCodes.alternateSdlScancode(Keyboard.KEY_DECIMAL));
    }

    @Test
    void theMainKeyboardPeriodAndTheKeypadCommaKeepTheirOwnKeys() {
        assertEquals(Keyboard.KEY_PERIOD, KeyCodes.sdlKeycodeToLwjgl(SDLK_PERIOD));
        assertEquals(Keyboard.KEY_PERIOD, KeyCodes.sdlScancodeToLwjgl(SDL_SCANCODE_PERIOD));
        assertEquals(SDL_SCANCODE_PERIOD, KeyCodes.lwjglToSdlScancode(Keyboard.KEY_PERIOD));
        assertEquals(SDLK_PERIOD, KeyCodes.lwjglToSdlKeycode(Keyboard.KEY_PERIOD));
        assertEquals(SDL_SCANCODE_UNKNOWN, KeyCodes.alternateSdlScancode(Keyboard.KEY_PERIOD));

        assertEquals(Keyboard.KEY_NUMPADCOMMA, KeyCodes.sdlKeycodeToLwjgl(SDLK_KP_COMMA));
        assertEquals(Keyboard.KEY_NUMPADCOMMA, KeyCodes.sdlScancodeToLwjgl(SDL_SCANCODE_KP_COMMA));
        assertEquals(SDL_SCANCODE_KP_COMMA, KeyCodes.lwjglToSdlScancode(Keyboard.KEY_NUMPADCOMMA));
        assertEquals(SDLK_KP_COMMA, KeyCodes.lwjglToSdlKeycode(Keyboard.KEY_NUMPADCOMMA));
        assertEquals(SDL_SCANCODE_UNKNOWN, KeyCodes.alternateSdlScancode(Keyboard.KEY_NUMPADCOMMA));
    }

    @Test
    void keypadOperatorsAndEnterAreIndependentOfNumLock() {
        assertEquals('*', KeyCodes.characterFromSdlKeycode(SDLK_KP_MULTIPLY, SDL_KMOD_NONE));
        assertEquals('/', KeyCodes.characterFromSdlKeycode(SDLK_KP_DIVIDE, SDL_KMOD_NONE));
        assertEquals('-', KeyCodes.characterFromSdlKeycode(SDLK_KP_MINUS, SDL_KMOD_NONE));
        assertEquals('+', KeyCodes.characterFromSdlKeycode(SDLK_KP_PLUS, SDL_KMOD_NONE));
        assertEquals('\r', KeyCodes.characterFromSdlKeycode(SDLK_KP_ENTER, SDL_KMOD_NONE));
        assertEquals('\r', KeyCodes.characterFromSdlKeycode(SDLK_RETURN, SDL_KMOD_NONE));
    }

    @Test
    void keypadPunctuationIsIndependentOfNumLockToo() {
        // '=' is an operator and ',' has no navigation meaning on any layout, so Num Lock does not change them.
        assertEquals('=', KeyCodes.characterFromSdlKeycode(SDLK_KP_EQUALS, SDL_KMOD_NONE));
        assertEquals('=', KeyCodes.characterFromSdlKeycode(SDLK_KP_EQUALS, SDL_KMOD_NUM));
        assertEquals(',', KeyCodes.characterFromSdlKeycode(SDLK_KP_COMMA, SDL_KMOD_NONE));
        assertEquals(',', KeyCodes.characterFromSdlKeycode(SDLK_KP_COMMA, SDL_KMOD_NUM));
    }

    @Test
    void ordinaryKeysKeepTheirCharacters() {
        assertEquals('1', KeyCodes.characterFromSdlKeycode(SDLK_1, SDL_KMOD_NONE));
        assertEquals('a', KeyCodes.characterFromSdlKeycode(SDLK_A, SDL_KMOD_NONE));
        assertEquals('\0', KeyCodes.characterFromSdlKeycode(SDLK_KP_7, SDL_KMOD_NONE));
    }
}
