import { Code, ConnectError } from '@connectrpc/connect';

/** What to throw when a request can't be right, whoever sent it. */
export const invalid = (message: string) => new ConnectError(message, Code.InvalidArgument);
