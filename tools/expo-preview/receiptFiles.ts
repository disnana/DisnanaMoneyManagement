import { Platform } from 'react-native';

export const receiptSupported = Platform.OS === 'android';
export const newReceiptID = () => 'preview-receipt';
