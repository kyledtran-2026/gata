package net.peaxy.gata.chat.core.store;

import net.peaxy.gata.core.release.ImageRecord;
import net.peaxy.gata.core.release.ImageVia;

/**
 * An image as one chunk links to it.
 *
 * @param via      how the chunk reaches the image; decides whether it is shown with the passage or as related
 * @param position the image's place among the chunk's images, from 1
 */
public record LinkedImage(ImageRecord image, ImageVia via, int position) {
}
