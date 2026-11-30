/*
 * Hello Minecraft! Launcher
 * Copyright (C) 2020  huangyuhui <huanghongxun2008@126.com> and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tungsten.fclcore.download.game;

import com.tungsten.fclcore.game.Library;

import org.jetbrains.annotations.NotNull;

public class LibraryDownloadException extends Exception {
    private final Library library;

    public LibraryDownloadException(Library library, @NotNull Throwable cause) {
        super(buildMessage(library, cause), cause);

        this.library = library;
    }

    /**
     * 带上失败原因：只写「Unable to download library X」时，用户和日志都看不出
     * 是 403/404（镜像没收录该工件）还是超时（镜像 302 到不可达节点），
     * 这两种情况的处置完全不同。
     */
    private static String buildMessage(Library library, Throwable cause) {
        String reason = cause.getMessage();
        if (reason == null || reason.trim().isEmpty())
            return "Unable to download library " + library;
        reason = reason.trim();
        if (reason.length() > 160)
            reason = reason.substring(0, 160) + "...";
        return "Unable to download library " + library + " (" + reason + ")";
    }

    public Library getLibrary() {
        return library;
    }
}
