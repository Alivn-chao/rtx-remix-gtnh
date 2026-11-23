package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;

import static org.lwjgl.sdl.SDLError.SDL_GetError;
import static org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty;
import static org.lwjgl.sdl.SDLVideo.*;

/** Gives the Remix runtime a resize target independent of Minecraft's OpenGL window. */
@Lwjgl3Aware
final class OffscreenResizeWindow {
    final long hwnd;
    private final long window;
    private int width;
    private int height;

    private OffscreenResizeWindow(long window, long hwnd, int width, int height) {
        this.window = window;
        this.hwnd = hwnd;
        this.width = width;
        this.height = height;
    }

    static OffscreenResizeWindow create(int width, int height) {
        return MainThreadExec.runOnMainThread(() -> {
            long window = SDL_CreateWindow("RTX Remix resize target", width, height,
                    SDL_WINDOW_HIDDEN | SDL_WINDOW_RESIZABLE);
            if (window == 0) throw new IllegalStateException(SDL_GetError());
            long hwnd = SDL_GetPointerProperty(SDL_GetWindowProperties(window), SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0);
            if (hwnd == 0) {
                SDL_DestroyWindow(window);
                throw new IllegalStateException("No native HWND for RTX Remix resize target");
            }
            return new OffscreenResizeWindow(window, hwnd, width, height);
        });
    }

    boolean resize(int width, int height) {
        if (this.width == width && this.height == height) return false;
        // A refused size should not trigger a new SDL request on every frame.
        this.width = width;
        this.height = height;
        MainThreadExec.runOnMainThread(() -> {
            if (!SDL_SetWindowSize(window, width, height) || !SDL_SyncWindow(window)) {
                throw new IllegalStateException(SDL_GetError());
            }
        });
        return true;
    }

    void destroy() {
        MainThreadExec.runOnMainThread(() -> SDL_DestroyWindow(window));
    }
}
