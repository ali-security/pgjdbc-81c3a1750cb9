/*
 * Copyright (c) 2023, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.ssl;

import org.postgresql.util.GT;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads SSL certificate and key files ({@code sslrootcert}, {@code sslcert}, {@code sslkey} and
 * {@code sslfactoryarg=file:...}) into memory before they are handed to the JDK parsers.
 *
 * <p>Only regular files are accepted, and no more than {@link #MAX_FILE_SIZE} bytes are read. This
 * prevents an endless or blocking source such as {@code /dev/zero}, {@code /dev/urandom} or a named
 * pipe from making the connection attempt hang while consuming CPU and memory.</p>
 */
final class CertificateFileReader {
  /**
   * Maximum size of a certificate or key file, in bytes.
   */
  static final int MAX_FILE_SIZE = 10 * 1024 * 1024;

  private CertificateFileReader() {
  }

  /**
   * Reads the given certificate or key file, limiting its size to {@link #MAX_FILE_SIZE} bytes.
   *
   * @param path path of the file to read
   * @return the contents of the file
   * @throws FileNotFoundException if the file does not exist or is not a regular file
   * @throws IOException if the file cannot be read or exceeds the maximum size
   */
  static byte[] readFile(String path) throws IOException {
    return readFile(new File(path), MAX_FILE_SIZE);
  }

  /**
   * Reads the given certificate or key file, limiting its size to {@code maxSize} bytes.
   *
   * @param file the file to read
   * @param maxSize maximum number of bytes to read
   * @return the contents of the file
   * @throws FileNotFoundException if the file does not exist or is not a regular file
   * @throws IOException if the file cannot be read or exceeds the maximum size
   */
  static byte[] readFile(File file, int maxSize) throws IOException {
    // Do not open non-regular files: devices like /dev/zero never end, and opening a named pipe
    // blocks until a writer appears. A missing file is reported by FileInputStream below, just
    // like it was before the size limit was introduced.
    if (file.exists() && !file.isFile()) {
      throw new FileNotFoundException(
          GT.tr("File {0} is not a regular file.", file.getPath()));
    }
    // File.length() is not trusted: the file might grow while it is being read
    try (InputStream in = new FileInputStream(file)) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      long total = 0;
      int read;
      while ((read = in.read(buffer)) != -1) {
        total += read;
        if (total > maxSize) {
          throw new IOException(
              GT.tr("File {0} exceeds the maximum allowed size of {1} bytes.",
                  file.getPath(), String.valueOf(maxSize)));
        }
        out.write(buffer, 0, read);
      }
      return out.toByteArray();
    }
  }
}
