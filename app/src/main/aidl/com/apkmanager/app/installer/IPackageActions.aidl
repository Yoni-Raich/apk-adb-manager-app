package com.apkmanager.app.installer;

import android.os.ParcelFileDescriptor;

interface IPackageActions {
    void destroy() = 16777114;
    String install(in ParcelFileDescriptor[] parts, int userId) = 1;
    String uninstall(String packageName, int userId) = 2;
}
